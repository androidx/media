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

import static androidx.media3.common.util.Util.newSingleThreadExecutor;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static java.util.concurrent.TimeUnit.MILLISECONDS;

import android.annotation.SuppressLint;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import androidx.annotation.GuardedBy;
import androidx.annotation.RequiresApi;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.Log;
import androidx.media3.common.video.AsyncFrame;
import androidx.media3.common.video.DefaultHardwareBufferFrame;
import androidx.media3.common.video.Frame;
import androidx.media3.common.video.FrameWriter;
import androidx.media3.common.video.HardwareBufferFrame;
import androidx.media3.common.video.HardwareBufferPool;
import androidx.media3.common.video.HardwareBufferPool.HardwareBufferWithFence;
import androidx.media3.common.video.SurfaceHolderFrameWriter;
import androidx.media3.common.video.SyncFenceWrapper;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import org.jspecify.annotations.Nullable;

/**
 * A {@link FrameWriter} that outputs frames to a {@link SurfaceView} using {@link
 * SurfaceControl.Transaction}.
 *
 * <p>{@link FrameWriter} methods and {@link #setSurfaceView} can be called from any thread.
 * UI-thread operations ({@link SurfaceHolder#setFixedSize} and initial surface attachment) are
 * posted with {@link View#post}. Frames from {@link #queueInputFrame} are presented on an internal
 * thread, which also handles {@link #signalEndOfStream()}, so {@link
 * SurfaceHolderFrameWriter.Listener#onEnded()} is called after all previously queued frames are
 * processed.
 */
@RequiresApi(35)
/* package */ final class SurfaceViewFrameWriter implements FrameWriter, SurfaceHolder.Callback {

  // Keeps the producer pipelined while SurfaceFlinger holds displayed and queued frames.
  @VisibleForTesting /* package */ static final int CAPACITY = 4;

  private static final String TAG = "SurfaceViewFrameWriter";
  // USAGE_COMPOSER_OVERLAY for SurfaceFlinger presentation; USAGE_GPU_SAMPLED_IMAGE for GPU
  // composition fallback and compatibility with HardwareBufferPool.
  private static final @Frame.Usage long REQUIRED_USAGE_FLAGS =
      Frame.USAGE_COMPOSER_OVERLAY | Frame.USAGE_GPU_SAMPLED_IMAGE;
  // Maximum time to wait for pending transactions to finish in close().
  private static final long CLOSE_TIMEOUT_MS = 5_000;

  private final Object lock;
  private final SurfaceHolderFrameWriter.Listener listener;
  private final Executor listenerExecutor;
  private final ExecutorService transactionExecutor;
  private final SurfaceControl surfaceControl;
  private final HardwareBufferPool hardwareBufferPool;

  @GuardedBy("lock")
  private @Nullable SurfaceView surfaceView;

  @GuardedBy("lock")
  private @Nullable Format currentFormat;

  @GuardedBy("lock")
  private @Frame.Usage long currentUsageFlags;

  @GuardedBy("lock")
  private int surfaceWidth;

  @GuardedBy("lock")
  private int surfaceHeight;

  // Whether surfaceControl is attached to the current SurfaceView. Set in surfaceCreated() and
  // cleared when the surface is destroyed, the SurfaceView changes, or on close().
  @GuardedBy("lock")
  private boolean isSurfaceControlAttached;

  // Whether surfaceControl holds the last presented buffer. Kept while the surface is destroyed so
  // the frame shows again when the surface is recreated.
  @GuardedBy("lock")
  private boolean isBufferLatchedToSurfaceControl;

  @GuardedBy("lock")
  private @Nullable Runnable wakeupListener;

  @GuardedBy("lock")
  private boolean isClosed;

  /**
   * Creates an instance.
   *
   * @param listener The {@link SurfaceHolderFrameWriter.Listener}.
   * @param listenerExecutor The {@link Executor} on which listener methods are called.
   */
  /* package */ SurfaceViewFrameWriter(
      SurfaceHolderFrameWriter.Listener listener, Executor listenerExecutor) {
    lock = new Object();
    this.listener = listener;
    this.listenerExecutor = listenerExecutor;
    transactionExecutor = newSingleThreadExecutor("SurfaceViewFrameWriter:TransactionThread");
    surfaceControl = new SurfaceControl.Builder().setName(TAG).build();
    hardwareBufferPool = new HardwareBufferPool(CAPACITY);
    surfaceWidth = C.LENGTH_UNSET;
    surfaceHeight = C.LENGTH_UNSET;
  }

  // FrameWriter implementation

  @Override
  public Info getInfo() {
    return SurfaceViewFrameWriter::isFormatSupported;
  }

  /**
   * {@inheritDoc}
   *
   * <p>If {@link Format#pixelFormat} is unset (i.e. {@link Format#NO_VALUE}), it defaults to {@link
   * HardwareBuffer#RGBA_1010102} for HDR, or {@link HardwareBuffer#RGBA_8888} for SDR.
   */
  @Override
  public void configure(Format format, @Frame.Usage long usage) {
    synchronized (lock) {
      checkState(!isClosed);
      checkArgument(isFormatSupported(format, usage), "Unsupported format: %s", format);
      // No-op if already configured with the same format and usage.
      if (format.equals(currentFormat) && usage == currentUsageFlags) {
        return;
      }
      currentFormat = format;
      currentUsageFlags = usage;
      wakeupListener = null;
      clearLatchedBuffer();
      if (surfaceView != null) {
        SurfaceView targetSurfaceView = surfaceView;
        targetSurfaceView.post(() -> {
          synchronized (lock) {
            if (!Objects.equals(targetSurfaceView, surfaceView)
                || !Objects.equals(format, currentFormat)) {
              return;
            }
            // Set the holder's fixed size to the buffer dimensions so SurfaceView scales its
            // SurfaceControl (and thus our child SurfaceControl) to fit the view bounds.
            targetSurfaceView.getHolder().setFixedSize(format.width, format.height);
          }
        });
      }
    }
  }

  @Override
  public @Nullable AsyncFrame dequeueInputFrame(Executor wakeupExecutor, Runnable wakeupListener) {
    Format format;
    @Nullable HardwareBufferWithFence hardwareBufferWithFence = null;
    synchronized (lock) {
      @Nullable Format currentFormat = this.currentFormat;
      checkState(currentFormat != null, "configure() must be called before dequeueInputFrame()");
      if (isClosed) {
        return null;
      }
      format = currentFormat;
      if (isOutputReady()) {
        @Frame.Usage long usageFlags = currentUsageFlags | REQUIRED_USAGE_FLAGS;
        hardwareBufferWithFence =
            hardwareBufferPool.get(
                format, usageFlags, /* wakeupListener= */ this::maybeNotifyWakeupListener);
      }
      if (hardwareBufferWithFence == null) {
        this.wakeupListener = () -> wakeupExecutor.execute(wakeupListener);
        return null;
      }
      this.wakeupListener = null;
    }
    return new AsyncFrame(
        new DefaultHardwareBufferFrame.Builder(hardwareBufferWithFence.hardwareBuffer)
            .setFormat(format)
            .build(),
        hardwareBufferWithFence.acquireFence);
  }

  @Override
  public void queueInputFrame(Frame frame, @Nullable SyncFenceWrapper writeCompleteFence) {
    checkArgument(frame instanceof HardwareBufferFrame);
    @Nullable Object displayTimeNs = frame.getMetadata().get(Frame.KEY_DISPLAY_TIME_NS);
    checkArgument(displayTimeNs == null || displayTimeNs instanceof Long);
    long releaseTimeNs =
        displayTimeNs != null && (Long) displayTimeNs != C.TIME_UNSET
            ? (Long) displayTimeNs
            : System.nanoTime();
    HardwareBufferFrame hardwareBufferFrame = (HardwareBufferFrame) frame;
    synchronized (lock) {
      if (!isClosed) {
        transactionExecutor.execute(
            () -> applyFrameTransaction(hardwareBufferFrame, writeCompleteFence, releaseTimeNs));
        return;
      }
    }
    hardwareBufferPool.recycle(hardwareBufferFrame.getHardwareBuffer(), writeCompleteFence);
  }

  @Override
  public void signalEndOfStream() {
    synchronized (lock) {
      if (isClosed) {
        return;
      }
      transactionExecutor.execute(() -> {
        synchronized (lock) {
          if (isClosed) {
            return;
          }
        }
        listenerExecutor.execute(listener::onEnded);
      });
    }
  }

  @Override
  public void close() {
    synchronized (lock) {
      if (isClosed) {
        return;
      }
      isClosed = true;
      wakeupListener = null;
      try {
        if (surfaceView != null) {
          surfaceView.getHolder().removeCallback(this);
          surfaceView = null;
        }
        // Release the latched buffer back to HardwareBufferPool so it can be closed on teardown.
        detachSurfaceControl(/* clearBuffer= */ true);
      } finally {
        surfaceControl.release();
        transactionExecutor.shutdown();
        hardwareBufferPool.release();
      }
    }
    try {
      if (!transactionExecutor.awaitTermination(CLOSE_TIMEOUT_MS, /* unit= */ MILLISECONDS)) {
        Log.w(TAG, "Timed out waiting for transaction executor to terminate.");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  // SurfaceHolder.Callback implementation

  @Override
  public void surfaceCreated(SurfaceHolder holder) {
    synchronized (lock) {
      // setSurfaceView() also calls this method directly if the surface already exists, so ignore
      // it if already attached. Also ignore stale callbacks from a previous SurfaceView or close().
      if (isSurfaceControlAttached || !isSurfaceHolderFromCurrentSurfaceView(holder)) {
        return;
      }
      @Nullable SurfaceControl parentSurfaceControl = checkNotNull(surfaceView).getSurfaceControl();
      checkState(parentSurfaceControl != null && parentSurfaceControl.isValid());
      try (SurfaceControl.Transaction transaction = new SurfaceControl.Transaction()) {
        transaction
            .reparent(surfaceControl, parentSurfaceControl)
            // Place above the SurfaceView's own buffer layer (z-order 0).
            .setLayer(surfaceControl, /* z= */ 1)
            .setVisibility(surfaceControl, /* visible= */ true)
            .apply();
      }
      isSurfaceControlAttached = true;
      Rect surfaceFrame = holder.getSurfaceFrame();
      surfaceWidth = surfaceFrame.width();
      surfaceHeight = surfaceFrame.height();
    }
    maybeNotifyWakeupListener();
  }

  @Override
  public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    synchronized (lock) {
      // Ignore if not yet attached (e.g. surfaceCreated() could not attach yet) or if this is a
      // stale callback from a previous SurfaceView or after close().
      if (!isSurfaceControlAttached || !isSurfaceHolderFromCurrentSurfaceView(holder)) {
        return;
      }
      surfaceWidth = width;
      surfaceHeight = height;
    }
    maybeNotifyWakeupListener();
  }

  @Override
  public void surfaceDestroyed(SurfaceHolder holder) {
    synchronized (lock) {
      if (isSurfaceHolderFromCurrentSurfaceView(holder)) {
        // Keep the last buffer latched to the off-screen SurfaceControl so SurfaceFlinger
        // re-displays it automatically when re-attached in surfaceCreated() (e.g. while paused).
        detachSurfaceControl(/* clearBuffer= */ false);
      }
    }
  }

  /**
   * Sets the {@link SurfaceView} on which frames are presented.
   *
   * <p>Setting the {@link SurfaceView} that is already in use, or calling this method after {@link
   * #close()}, has no effect.
   *
   * @param surfaceView The {@link SurfaceView}, or {@code null} to clear the output.
   */
  /* package */ void setSurfaceView(@Nullable SurfaceView surfaceView) {
    synchronized (lock) {
      if (isClosed || Objects.equals(surfaceView, this.surfaceView)) {
        return;
      }
      if (this.surfaceView != null) {
        this.surfaceView.getHolder().removeCallback(this);
        // Release the latched buffer back to HardwareBufferPool so the previous view's frame is
        // not shown on a new SurfaceView or held indefinitely when cleared.
        detachSurfaceControl(/* clearBuffer= */ true);
      }
      this.surfaceView = surfaceView;
      if (surfaceView == null) {
        return;
      }
      surfaceView.getHolder().addCallback(this);
    }
    surfaceView.post(() -> {
      SurfaceHolder surfaceHolder = surfaceView.getHolder();
      synchronized (lock) {
        if (!Objects.equals(surfaceView, this.surfaceView)) {
          return;
        }
        if (currentFormat != null) {
          surfaceHolder.setFixedSize(currentFormat.width, currentFormat.height);
        }
      }
      @Nullable Surface surface = surfaceHolder.getSurface();
      if (surface != null && surface.isValid()) {
        surfaceCreated(surfaceHolder);
      }
    });
  }

  @SuppressLint("WrongConstant") // Frame.Usage values match HardwareBuffer.Usage values.
  private static boolean isFormatSupported(Format format, @Frame.Usage long usage) {
    if (format.colorInfo == null
        || format.width <= 0
        || format.height <= 0
        || format.rotationDegrees != 0) {
      return false;
    }
    int pixelFormat =
        format.pixelFormat != Format.NO_VALUE
            ? format.pixelFormat
            : ColorInfo.isTransferHdr(format.colorInfo)
                ? HardwareBuffer.RGBA_1010102
                : HardwareBuffer.RGBA_8888;
    try {
      return HardwareBuffer.isSupported(
          format.width, format.height, pixelFormat, /* layers= */ 1, usage | REQUIRED_USAGE_FLAGS);
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  private void applyFrameTransaction(
      HardwareBufferFrame frame,
      @Nullable SyncFenceWrapper writeCompleteFence,
      long releaseTimeNs) {
    HardwareBuffer hardwareBuffer = frame.getHardwareBuffer();
    Format format = frame.getFormat();
    boolean shouldPresentBuffer;
    @Nullable RuntimeException presentationException = null;
    synchronized (lock) {
      // Drop frames dequeued before a resize to avoid presenting mismatched dimensions.
      shouldPresentBuffer =
          isOutputReady() && format.width == surfaceWidth && format.height == surfaceHeight;
      if (shouldPresentBuffer) {
        SurfaceControl.Transaction transaction = new SurfaceControl.Transaction();
        try {
          transaction =
              transaction
                  .setBuffer(
                      surfaceControl,
                      hardwareBuffer,
                      writeCompleteFence != null ? writeCompleteFence.asSyncFence() : null,
                      /* releaseCallback= */ releaseFence -> {
                        // SurfaceFlinger passes an invalid SyncFence when nothing is still reading
                        // the buffer, for example when it was replaced before being composited.
                        @Nullable SyncFenceWrapper fence = null;
                        if (releaseFence.isValid()) {
                          fence = SyncFenceWrapper.of(releaseFence);
                        } else {
                          releaseFence.close();
                        }
                        hardwareBufferPool.recycle(hardwareBuffer, fence);
                      })
                  .setDataSpace(surfaceControl, checkNotNull(format.colorInfo).toDataSpace())
                  .setDesiredPresentTimeNanos(releaseTimeNs);
          transaction.apply();
          isBufferLatchedToSurfaceControl = true;
        } catch (RuntimeException e) {
          presentationException = e;
        } finally {
          transaction.close();
        }
      }
    }
    if (!shouldPresentBuffer || presentationException != null) {
      hardwareBufferPool.recycle(hardwareBuffer, writeCompleteFence);
      if (presentationException != null) {
        VideoFrameProcessingException exception =
            VideoFrameProcessingException.from(presentationException);
        listenerExecutor.execute(() -> listener.onError(exception));
      }
      return;
    }
    if (writeCompleteFence != null) {
      writeCompleteFence.close();
    }
    listenerExecutor.execute(
        () -> listener.onFrameAboutToBeRendered(frame.getContentTimeUs(), releaseTimeNs, format));
  }

  @GuardedBy("lock")
  private boolean isSurfaceHolderFromCurrentSurfaceView(SurfaceHolder holder) {
    return surfaceView != null && Objects.equals(holder, surfaceView.getHolder());
  }

  @GuardedBy("lock")
  private boolean isOutputReady() {
    @Nullable Format currentFormat = this.currentFormat;
    return !isClosed
        && isSurfaceControlAttached
        && currentFormat != null
        && surfaceWidth == currentFormat.width
        && surfaceHeight == currentFormat.height;
  }

  private void maybeNotifyWakeupListener() {
    Runnable listenerToRun;
    synchronized (lock) {
      if (!isOutputReady() || wakeupListener == null) {
        return;
      }
      listenerToRun = wakeupListener;
      wakeupListener = null;
    }
    listenerToRun.run();
  }

  /** Releases the last latched buffer from {@link #surfaceControl} back to the pool. */
  @GuardedBy("lock")
  private void clearLatchedBuffer() {
    if (!isBufferLatchedToSurfaceControl) {
      return;
    }
    try (SurfaceControl.Transaction transaction = new SurfaceControl.Transaction()) {
      // Passing a null buffer releases the last displayed buffer from the SurfaceControl.
      transaction.setBuffer(surfaceControl, /* buffer= */ null).apply();
    }
    isBufferLatchedToSurfaceControl = false;
  }

  @GuardedBy("lock")
  private void detachSurfaceControl(boolean clearBuffer) {
    boolean shouldClearBuffer = clearBuffer && isBufferLatchedToSurfaceControl;
    if (!isSurfaceControlAttached && !shouldClearBuffer) {
      return;
    }
    SurfaceControl.Transaction transaction = new SurfaceControl.Transaction();
    try {
      if (shouldClearBuffer) {
        // Passing a null buffer releases the last displayed buffer from the SurfaceControl.
        transaction = transaction.setBuffer(surfaceControl, /* buffer= */ null);
      }
      if (isSurfaceControlAttached) {
        transaction =
            transaction
                .setVisibility(surfaceControl, /* visible= */ false)
                .reparent(surfaceControl, /* newParent= */ null);
      }
      transaction.apply();
    } finally {
      transaction.close();
    }
    if (shouldClearBuffer) {
      isBufferLatchedToSurfaceControl = false;
    }
    isSurfaceControlAttached = false;
    surfaceWidth = C.LENGTH_UNSET;
    surfaceHeight = C.LENGTH_UNSET;
  }
}
