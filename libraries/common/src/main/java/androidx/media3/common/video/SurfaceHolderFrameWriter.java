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

import static android.os.Build.VERSION.SDK_INT;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;

import android.graphics.Bitmap;
import android.graphics.Bitmap.Config;
import android.graphics.ImageFormat;
import android.graphics.PixelFormat;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageWriter;
import android.view.Surface;
import android.view.SurfaceHolder;
import androidx.annotation.GuardedBy;
import androidx.annotation.RequiresApi;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.ExperimentalApi;
import androidx.media3.common.util.Log;
import androidx.media3.common.video.DefaultImagePlanesFrame.DefaultPlane;
import androidx.media3.common.video.HardwareBufferPool.HardwareBufferWithFence;
import com.google.common.collect.ImmutableList;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.Executor;
import org.jspecify.annotations.Nullable;

/** A {@link FrameWriter} that outputs frames to a {@link SurfaceHolder}. */
@ExperimentalApi // TODO: b/498176910 Remove once FrameWriter is production ready.
public final class SurfaceHolderFrameWriter implements FrameWriter, SurfaceHolder.Callback {

  /** A listener for {@link SurfaceHolderFrameWriter} events. */
  public interface Listener {
    /**
     * Called when a video frame is about to be rendered.
     *
     * @param presentationTimeUs The presentation time of the frame, in microseconds.
     * @param releaseTimeNs The system time at which the frame should be displayed, in nanoseconds.
     *     Can be compared to {@link System#nanoTime()}. It will be {@link C#TIME_UNSET}, if the
     *     frame is rendered immediately.
     * @param format The format associated with the frame.
     */
    void onFrameAboutToBeRendered(long presentationTimeUs, long releaseTimeNs, Format format);

    /**
     * Called when an error occurs.
     *
     * @param videoFrameProcessingException The error.
     */
    void onError(VideoFrameProcessingException videoFrameProcessingException);

    /** Called when video output ends. */
    void onEnded();
  }

  private static final String TAG = "SHFrameWriter";

  private static final int CAPACITY = 2;
  private static final long FENCE_WAIT_TIMEOUT_MS = 500;

  private final Object lock;

  private final Executor surfaceHolderExecutor;

  @GuardedBy("lock")
  private @Nullable SurfaceHolder surfaceHolder;

  @GuardedBy("lock")
  private @Nullable Format currentFormat;

  @GuardedBy("lock")
  private long currentUsageFlags;

  @GuardedBy("lock")
  private @Nullable ImageWriter imageWriter;

  @GuardedBy("lock")
  private int unqueuedDequeuedImageCount;

  @GuardedBy("lock")
  private @Nullable Surface surface;

  @GuardedBy("lock")
  private boolean isSurfaceChangeRequested;

  @GuardedBy("lock")
  private @Nullable Runnable wakeupListener;

  // The last displayed HardwareBuffer. Retained across surface changes to allow showing the last
  // as soon as surfaceChanged is called.
  // Retaining this buffer incurs extra memory cost.
  @GuardedBy("lock")
  private @Nullable HardwareBuffer lastQueuedHardwareBuffer;

  private final Listener listener;

  private final Executor listenerExecutor;

  private final @Nullable HardwareBufferPool hardwareBufferPool;
  private final @Nullable HardwareBufferNativeHelpers hardwareBufferNativeHelpers;

  /**
   * Creates a new instance that returns {@link HardwareBufferFrame}s that are directly dequeued
   * from an {@link ImageWriter} linked to the output {@link SurfaceHolder#getSurface()}.
   *
   * @param surfaceHolder The {@link SurfaceHolder} to which frames will be written, or {@code null}
   *     if not yet available.
   * @param surfaceHolderExecutor The {@link Executor} on which the surface holder methods will be
   *     called.
   * @param listener The {@link Listener}.
   * @param listenerExecutor The {@link Executor} on which the listener methods will be called.
   */
  @RequiresApi(33)
  public static SurfaceHolderFrameWriter create(
      @Nullable SurfaceHolder surfaceHolder,
      Executor surfaceHolderExecutor,
      Listener listener,
      Executor listenerExecutor) {
    return new SurfaceHolderFrameWriter(
        surfaceHolder,
        surfaceHolderExecutor,
        listener,
        listenerExecutor,
        /* hardwareBufferNativeHelpers= */ null);
  }

  /**
   * Creates a new instance that returns video frames that will be written to the output {@link
   * SurfaceHolder#getSurface()}.
   *
   * <p>Below API 28, {@link #dequeueInputFrame} returns an {@link ImagePlanesFrame} wrapping an
   * {@link ImageWriter} buffer without intermediate copying, and {@code
   * hardwareBufferNativeHelpers} is ignored.
   *
   * <p>On API 28 to 32 (inclusive), {@link #dequeueInputFrame} returns a pre-allocated {@link
   * HardwareBufferFrame}. It is copied to the {@link ImageWriter} (via {@link
   * HardwareBufferNativeHelpers}) after the caller fills and {@linkplain #queueInputFrame queues}
   * it.
   *
   * <p>On API 33 and above, {@link #dequeueInputFrame} returns a {@link HardwareBufferFrame}
   * directly dequeued from the {@link ImageWriter} without intermediate copying, and {@code
   * hardwareBufferNativeHelpers} is only used to restore the last queued RGBA frame when the
   * surface is recreated.
   *
   * @param surfaceHolder The {@link SurfaceHolder} to which frames will be written, or {@code null}
   *     if not yet available.
   * @param surfaceHolderExecutor The {@link Executor} on which the surface holder methods will be
   *     called.
   * @param listener The {@link Listener}.
   * @param listenerExecutor The {@link Executor} on which the listener methods will be called.
   * @param hardwareBufferNativeHelpers The {@link HardwareBufferNativeHelpers} used on API 28 to 32
   *     to copy intermediate {@link HardwareBuffer} instances to {@link HardwareBuffer} instances
   *     dequeued from {@link ImageWriter}, and on API 28+ to restore the last queued RGBA frame
   *     when the surface is recreated.
   */
  public static SurfaceHolderFrameWriter create(
      @Nullable SurfaceHolder surfaceHolder,
      Executor surfaceHolderExecutor,
      Listener listener,
      Executor listenerExecutor,
      HardwareBufferNativeHelpers hardwareBufferNativeHelpers) {
    return new SurfaceHolderFrameWriter(
        surfaceHolder,
        surfaceHolderExecutor,
        listener,
        listenerExecutor,
        hardwareBufferNativeHelpers);
  }

  private SurfaceHolderFrameWriter(
      @Nullable SurfaceHolder surfaceHolder,
      Executor surfaceHolderExecutor,
      Listener listener,
      Executor listenerExecutor,
      @Nullable HardwareBufferNativeHelpers hardwareBufferNativeHelpers) {
    if (SDK_INT < 33) {
      checkState(hardwareBufferNativeHelpers != null);
    }
    lock = new Object();
    this.surfaceHolder = surfaceHolder;
    this.surfaceHolderExecutor = surfaceHolderExecutor;
    this.listener = listener;
    this.listenerExecutor = listenerExecutor;
    this.hardwareBufferNativeHelpers = hardwareBufferNativeHelpers;
    this.hardwareBufferPool = SDK_INT >= 28 ? new HardwareBufferPool(CAPACITY) : null;
    if (surfaceHolder != null) {
      surfaceHolder.addCallback(this);
    }
  }

  /**
   * Sets the {@link SurfaceHolder} to which frames will be written.
   *
   * <p>Setting the {@link SurfaceHolder} that is already in use has no effect.
   *
   * @param surfaceHolder The {@link SurfaceHolder}, or {@code null} to clear the output.
   */
  public void setSurfaceHolder(@Nullable SurfaceHolder surfaceHolder) {
    synchronized (lock) {
      if (surfaceHolder == this.surfaceHolder) {
        // Resetting the same holder would close the ImageWriter and resize the surface, which
        // triggers surfaceChanged() callbacks for all the holder's listeners.
        return;
      }
      if (this.surfaceHolder != null) {
        this.surfaceHolder.removeCallback(this);
      }
      this.surfaceHolder = surfaceHolder;
      if (SDK_INT >= 28 && lastQueuedHardwareBuffer != null) {
        lastQueuedHardwareBuffer.close();
        lastQueuedHardwareBuffer = null;
      }
      closeImageWriter();
      if (surfaceHolder != null) {
        surfaceHolder.addCallback(this);
        // Re-trigger surface format change for the new surface.
        Format currentFormat = this.currentFormat;
        if (currentFormat != null) {
          isSurfaceChangeRequested = true;
          surfaceHolderExecutor.execute(
              () -> surfaceHolder.setFixedSize(/* width= */ 1, /* height= */ 1));
        }
      }
    }
  }

  @Override
  public Info getInfo() {
    return (format, usageFlags) -> isFormatSupported(format);
  }

  /**
   * {@inheritDoc}
   *
   * <p>If {@link Format#pixelFormat} is unset (i.e. {@link Format#NO_VALUE}), it defaults to {@link
   * ImageFormat#YV12} below API 28, {@link HardwareBuffer#RGBA_1010102} for HDR on API 34+, or
   * {@link HardwareBuffer#RGBA_8888} for SDR on API 28+.
   */
  @Override
  public void configure(Format format, @Frame.Usage long usage) {
    checkArgument(isFormatSupported(format), "Unsupported format: %s", format);
    synchronized (lock) {
      if (format.equals(currentFormat) && usage == currentUsageFlags) {
        return;
      }
      currentFormat = format;
      currentUsageFlags = usage;
      if (SDK_INT >= 28 && lastQueuedHardwareBuffer != null) {
        lastQueuedHardwareBuffer.close();
        lastQueuedHardwareBuffer = null;
      }
      closeImageWriter();
      if (surfaceHolder == null) {
        return;
      }
      isSurfaceChangeRequested = true;
      // Set the size to an arbitrary value in order to trigger a surfaceChanged() callback,
      // in case the previously set SurfaceHolder size matches the requested format.
      // There is no getter for size or format.
      SurfaceHolder surfaceHolder = checkNotNull(this.surfaceHolder);
      surfaceHolderExecutor.execute(
          () -> surfaceHolder.setFixedSize(/* width= */ 1, /* height= */ 1));
    }
  }

  @Override
  // TODO: b/507446982 - Handle ImageWriter blocking.
  public @Nullable AsyncFrame dequeueInputFrame(Executor wakeupExecutor, Runnable wakeupListener) {
    synchronized (lock) {
      Format currentFormat = this.currentFormat;
      long currentUsageFlags = this.currentUsageFlags;
      checkState(currentFormat != null, "configure() must be called before dequeueInputFrame()");

      if (imageWriter != null
          && !isSurfaceChangeRequested
          && unqueuedDequeuedImageCount < CAPACITY) {
        try {
          @Nullable AsyncFrame frame =
              SDK_INT < 28
                  ? dequeueImagePlanesFrame(currentFormat)
                  : dequeueHardwareBufferFrame(currentFormat, currentUsageFlags);
          if (frame != null) {
            unqueuedDequeuedImageCount++;
            return frame;
          }
        } catch (IllegalStateException e) {
          listenerExecutor.execute(() -> listener.onError(new VideoFrameProcessingException(e)));
          return null;
        }
      }
      // Waiting for capacity, an earlier surface format change, or an unset surface holder.
      this.wakeupListener = () -> wakeupExecutor.execute(wakeupListener);
      return null;
    }
  }

  @RequiresApi(28)
  @GuardedBy("lock")
  private @Nullable AsyncFrame dequeueHardwareBufferFrame(
      Format currentFormat, long currentUsageFlags) {
    // On API 33+ the usage flags can be directly set on ImageWriter, so the dequeued image
    // can be directly written to by the caller.
    // On API < 33, if no specific usage flags are requested, or CPU usage only is requested,
    // we can also use the dequeued buffer directly.
    if (SDK_INT >= 33
        || currentUsageFlags == 0
        || currentUsageFlags == HardwareBuffer.USAGE_CPU_WRITE_OFTEN) {
      InternalImage internalImage = dequeueInternalImage(/* needsCopy= */ false);
      @Nullable HardwareBuffer hardwareBuffer = null;
      try {
        hardwareBuffer = internalImage.image.getHardwareBuffer();
        checkState(hardwareBuffer != null, "Failed to get HardwareBuffer from Image");
        HardwareBuffer nonNullHardwareBuffer = hardwareBuffer;
        DefaultHardwareBufferFrame frame =
            new DefaultHardwareBufferFrame.Builder(
                    nonNullHardwareBuffer,
                    directExecutor(),
                    releaseFence -> {
                      try {
                        if (releaseFence != null) {
                          releaseFence.close();
                        }
                      } finally {
                        try {
                          nonNullHardwareBuffer.close();
                        } finally {
                          closeInternalImageIfUnqueued(internalImage);
                        }
                      }
                    })
                .setInternalImage(internalImage)
                .setFormat(currentFormat)
                .build();
        return new AsyncFrame(frame, /* acquireFence= */ null);
      } catch (RuntimeException | Error e) {
        try {
          if (hardwareBuffer != null) {
            hardwareBuffer.close();
          }
        } finally {
          internalImage.image.close();
        }
        throw e;
      }
    }

    checkState(hardwareBufferNativeHelpers != null);
    checkNotNull(hardwareBufferPool);
    // On API <33, create an intermediate frame with usage equal to the requested usage, that
    // can also be read by the CPU. This will be filled by the caller, then copied into the
    // buffer dequeued from ImageWriter via the JNI.
    @Nullable HardwareBufferWithFence bufferWithFence =
        hardwareBufferPool.get(
            currentFormat,
            currentUsageFlags | Frame.USAGE_CPU_READ_OFTEN,
            /* wakeupListener= */ () -> {});
    if (bufferWithFence == null) {
      return null;
    }
    @Nullable InternalImage internalImage = null;
    try {
      internalImage = dequeueInternalImage(/* needsCopy= */ true);
      InternalImage nonNullInternalImage = internalImage;
      DefaultHardwareBufferFrame frame =
          new DefaultHardwareBufferFrame.Builder(
                  bufferWithFence.hardwareBuffer,
                  directExecutor(),
                  releaseFence -> {
                    try {
                      checkNotNull(hardwareBufferPool)
                          .recycle(bufferWithFence.hardwareBuffer, releaseFence);
                    } finally {
                      closeInternalImageIfUnqueued(nonNullInternalImage);
                    }
                  })
              .setInternalImage(nonNullInternalImage)
              .setFormat(currentFormat)
              .build();
      return new AsyncFrame(frame, bufferWithFence.acquireFence);
    } catch (RuntimeException | Error e) {
      try {
        hardwareBufferPool.recycle(bufferWithFence.hardwareBuffer, bufferWithFence.acquireFence);
      } finally {
        if (internalImage != null) {
          internalImage.image.close();
        }
      }
      throw e;
    }
  }

  @GuardedBy("lock")
  private AsyncFrame dequeueImagePlanesFrame(Format currentFormat) {
    InternalImage internalImage = dequeueInternalImage(/* needsCopy= */ false);
    Image image = internalImage.image;
    try {
      Image.Plane[] planes = image.getPlanes();
      ImmutableList.Builder<ImagePlanesFrame.Plane> planeListBuilder = ImmutableList.builder();
      for (Image.Plane plane : planes) {
        planeListBuilder.add(
            new DefaultPlane(plane.getBuffer(), plane.getRowStride(), plane.getPixelStride()));
      }
      Format frameFormat =
          currentFormat.pixelFormat == Format.NO_VALUE
              ? currentFormat.buildUpon().setPixelFormat(image.getFormat()).build()
              : currentFormat;
      DefaultImagePlanesFrame frame =
          new DefaultImagePlanesFrame.Builder(
                  planeListBuilder.build(),
                  frameFormat,
                  directExecutor(),
                  releaseFence -> {
                    try {
                      if (releaseFence != null) {
                        releaseFence.close();
                      }
                    } finally {
                      closeInternalImageIfUnqueued(internalImage);
                    }
                  })
              .setInternalImage(internalImage)
              .build();
      return new AsyncFrame(frame, /* acquireFence= */ null);
    } catch (RuntimeException | Error e) {
      image.close();
      throw e;
    }
  }

  @Override
  @SuppressWarnings("ReferenceEquality") // Checks if ImageWriter was recreated.
  public void queueInputFrame(Frame frame, @Nullable SyncFenceWrapper writeCompleteFence) {
    InternalImage internalImage;
    if (SDK_INT < 28) {
      checkArgument(
          frame instanceof DefaultImagePlanesFrame,
          "Unsupported frame type %s for API level %s",
          frame.getClass().getName(),
          SDK_INT);
      internalImage =
          (InternalImage) checkNotNull(((DefaultImagePlanesFrame) frame).getInternalImage());
    } else {
      checkArgument(
          frame instanceof DefaultHardwareBufferFrame,
          "Unsupported frame type %s for API level %s",
          frame.getClass().getName(),
          SDK_INT);
      internalImage =
          (InternalImage) checkNotNull(((DefaultHardwareBufferFrame) frame).getInternalImage());
    }
    @Nullable Runnable wakeupListenerToRun = null;
    long releaseTimeNs = C.TIME_UNSET;
    try {
      Image image = internalImage.image;
      ImageWriter imageWriterFromFrame = internalImage.imageWriter;
      if (writeCompleteFence != null && SDK_INT < 33) {
        boolean fenceSignaled;
        try {
          fenceSignaled = writeCompleteFence.awaitMs(FENCE_WAIT_TIMEOUT_MS);
        } finally {
          writeCompleteFence.close();
          writeCompleteFence = null;
        }
        if (!fenceSignaled) {
          Log.w(TAG, "Failed to wait for fence; dropping frame.");
          return;
        }
      }
      synchronized (lock) {
        if (this.imageWriter != imageWriterFromFrame) {
          // The ImageWriter has changed since this frame was dequeued. The previous writer was
          // closed and this image can no longer be used.
          return;
        }

        if (writeCompleteFence != null && SDK_INT >= 33) {
          try {
            image.setFence(writeCompleteFence.asSyncFence());
          } catch (IOException | IllegalStateException e) {
            listenerExecutor.execute(() -> listener.onError(new VideoFrameProcessingException(e)));
            return;
          }
        }

        if (SDK_INT >= 28
            && !tryPrepareHardwareBufferFrameForQueueing((DefaultHardwareBufferFrame) frame)) {
          return;
        }

        Object value = frame.getMetadata().get(Frame.KEY_DISPLAY_TIME_NS);
        if (value instanceof Number) {
          releaseTimeNs = ((Number) value).longValue();
          if (releaseTimeNs != C.TIME_UNSET) {
            image.setTimestamp(releaseTimeNs);
          }
        }

        @Nullable HardwareBuffer newLastQueuedHardwareBuffer = null;
        if (SDK_INT >= 28 && isBackupFrameRestorationSupported(image.getFormat())) {
          newLastQueuedHardwareBuffer = checkNotNull(image.getHardwareBuffer());
        }
        try {
          imageWriterFromFrame.queueInputImage(image);
          internalImage.isImageConsumed = true;
          unqueuedDequeuedImageCount--;
        } catch (IllegalStateException e) {
          listenerExecutor.execute(() -> listener.onError(new VideoFrameProcessingException(e)));
          return;
        } finally {
          if (!internalImage.isImageConsumed
              && SDK_INT >= 28
              && newLastQueuedHardwareBuffer != null) {
            newLastQueuedHardwareBuffer.close();
          }
        }
        if (SDK_INT >= 28) {
          if (lastQueuedHardwareBuffer != null) {
            lastQueuedHardwareBuffer.close();
          }
          lastQueuedHardwareBuffer = newLastQueuedHardwareBuffer;
        }
        if (!internalImage.needsCopy) {
          wakeupListenerToRun = this.wakeupListener;
          this.wakeupListener = null;
        }
      }
    } finally {
      try {
        if (writeCompleteFence != null) {
          writeCompleteFence.close();
        }
      } finally {
        ((ReferenceCounter) frame).release(/* releaseFence= */ null);
      }
    }

    if (wakeupListenerToRun != null) {
      wakeupListenerToRun.run();
    }
    long finalReleaseTimeNs = releaseTimeNs;
    listenerExecutor.execute(() ->
        listener.onFrameAboutToBeRendered(
            frame.getContentTimeUs(), finalReleaseTimeNs, frame.getFormat()));
  }

  @RequiresApi(28)
  @GuardedBy("lock")
  private boolean tryPrepareHardwareBufferFrameForQueueing(
      DefaultHardwareBufferFrame hardwareBufferFrame) {
    InternalImage internalImage =
        (InternalImage) checkNotNull(hardwareBufferFrame.getInternalImage());
    Image image = internalImage.image;
    if (internalImage.needsCopy) {
      checkState(hardwareBufferNativeHelpers != null);
      // Every call to image.getHardwareBuffer() returns a new reference that needs to be closed.
      try (HardwareBuffer imageWriterHardwareBuffer = checkNotNull(image.getHardwareBuffer())) {
        boolean copySuccess =
            hardwareBufferNativeHelpers.nativeCopyHardwareBufferToHardwareBuffer(
                hardwareBufferFrame.getHardwareBuffer(), imageWriterHardwareBuffer);
        if (!copySuccess) {
          listenerExecutor.execute(() ->
              listener.onError(
                  new VideoFrameProcessingException("Failed to copy HardwareBuffer via JNI.")));
          return false;
        }
      }
    }
    return true;
  }

  /** Closes {@code internalImage.image} if it has not been queued to {@link #imageWriter}. */
  @SuppressWarnings("ReferenceEquality")
  private void closeInternalImageIfUnqueued(InternalImage internalImage) {
    @Nullable Runnable wakeupListenerToRun = null;
    synchronized (lock) {
      boolean shouldWakeup = false;
      if (!internalImage.isImageConsumed) {
        internalImage.isImageConsumed = true;
        try {
          internalImage.image.close();
        } catch (RuntimeException e) {
          Log.w(TAG, "Failed to close unqueued Image", e);
        }
        if (this.imageWriter == internalImage.imageWriter) {
          unqueuedDequeuedImageCount--;
          shouldWakeup = true;
        }
      }
      if (shouldWakeup
          || (internalImage.needsCopy
              && this.imageWriter != null
              && !isSurfaceChangeRequested
              && unqueuedDequeuedImageCount < CAPACITY)) {
        wakeupListenerToRun = this.wakeupListener;
        this.wakeupListener = null;
      }
    }
    if (wakeupListenerToRun != null) {
      wakeupListenerToRun.run();
    }
  }

  @Override
  public void signalEndOfStream() {
    listenerExecutor.execute(listener::onEnded);
  }

  @Override
  public void close() {
    synchronized (lock) {
      if (SDK_INT >= 28 && lastQueuedHardwareBuffer != null) {
        lastQueuedHardwareBuffer.close();
        lastQueuedHardwareBuffer = null;
      }
      if (SDK_INT >= 28 && hardwareBufferPool != null) {
        hardwareBufferPool.release();
      }
      closeImageWriter();
      wakeupListener = null;
      if (surfaceHolder != null) {
        surfaceHolder.removeCallback(this);
        surfaceHolder = null;
      }
    }
  }

  @Override
  public void surfaceCreated(SurfaceHolder holder) {}

  @Override
  public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    synchronized (lock) {
      if (holder != surfaceHolder) {
        return;
      }
      Format currentFormat = this.currentFormat;
      if (currentFormat == null) {
        return;
      }
      int expectedPixelFormat = getPixelFormat(currentFormat);
      if (width != currentFormat.width
          || height != currentFormat.height
          || format != expectedPixelFormat) {
        this.surface = null;
        holder.setFixedSize(currentFormat.width, currentFormat.height);
        holder.setFormat(expectedPixelFormat);
        return;
      }
      if (imageWriter != null) {
        if (holder.getSurface().equals(this.surface)) {
          return;
        }
        closeImageWriter();
      }

      if (SDK_INT >= 33) {
        long usage = currentUsageFlags;
        if (isBackupFrameRestorationSupported(expectedPixelFormat)) {
          // Set CPU WRITE for lastQueuedHardwareBuffer content restoration, plus CPU READ for JNI
          // copy or GPU SAMPLED for Bitmap.wrapHardwareBuffer().
          usage |= HardwareBuffer.USAGE_CPU_WRITE_OFTEN;
          usage |=
              hardwareBufferNativeHelpers != null
                  ? HardwareBuffer.USAGE_CPU_READ_OFTEN
                  : HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE;
        }
        imageWriter =
            new ImageWriter.Builder(holder.getSurface())
                .setMaxImages(CAPACITY)
                .setUsage(usage)
                .setHardwareBufferFormat(expectedPixelFormat)
                .setDataSpace(checkNotNull(currentFormat.colorInfo).toDataSpace())
                .build();
      } else {
        imageWriter = ImageWriter.newInstance(holder.getSurface(), CAPACITY);
      }
      surface = holder.getSurface();
      isSurfaceChangeRequested = false;
      if (SDK_INT >= 28) {
        maybeRestoreBackupHardwareBufferFrame();
      }
      Runnable wakeupListener = this.wakeupListener;
      this.wakeupListener = null;
      if (wakeupListener != null) {
        wakeupListener.run();
      }
    }
  }

  @Override
  public void surfaceDestroyed(SurfaceHolder holder) {
    synchronized (lock) {
      closeImageWriter();
    }
  }

  /**
   * Attempt to write the contents of {@link #lastQueuedHardwareBuffer} via the {@link #imageWriter}
   * surface. This is a best-effort attempt, which will be skipped if buffer dimensions do not
   * match.
   */
  @RequiresApi(28)
  @GuardedBy("lock")
  private void maybeRestoreBackupHardwareBufferFrame() {
    ImageWriter imageWriter = this.imageWriter;
    if (imageWriter == null) {
      return;
    }
    HardwareBuffer lastQueuedHardwareBuffer = this.lastQueuedHardwareBuffer;
    if (lastQueuedHardwareBuffer == null || lastQueuedHardwareBuffer.isClosed()) {
      return;
    }
    int format = lastQueuedHardwareBuffer.getFormat();
    Image image;
    try {
      image = imageWriter.dequeueInputImage();
    } catch (RuntimeException e) {
      Log.w(TAG, "Failed to dequeue image for backup frame restoration", e);
      return;
    }
    boolean imageQueued = false;
    try {
      if (image.getWidth() != lastQueuedHardwareBuffer.getWidth()
          || image.getHeight() != lastQueuedHardwareBuffer.getHeight()
          || image.getFormat() != format) {
        return;
      }
      boolean restored = false;
      if (hardwareBufferNativeHelpers != null) {
        try (HardwareBuffer dstBuffer = checkNotNull(image.getHardwareBuffer())) {
          restored =
              hardwareBufferNativeHelpers.nativeCopyHardwareBufferToHardwareBuffer(
                  lastQueuedHardwareBuffer, dstBuffer);
        }
      } else if (SDK_INT >= 29) {
        restored = restoreBackupFrameViaBitmap(lastQueuedHardwareBuffer, image, format);
      }
      if (restored) {
        imageWriter.queueInputImage(image);
        imageQueued = true;
      }
    } catch (RuntimeException e) {
      Log.w(TAG, "Failed to restore backup frame", e);
    } finally {
      if (!imageQueued) {
        image.close();
      }
    }
  }

  @RequiresApi(29)
  private static boolean restoreBackupFrameViaBitmap(
      HardwareBuffer srcBuffer, Image dstImage, int format) {
    Bitmap wrappedBitmap = Bitmap.wrapHardwareBuffer(srcBuffer, /* colorSpace= */ null);
    if (wrappedBitmap == null) {
      return false;
    }
    try {
      Bitmap bitmap = wrappedBitmap.copy(getBitmapConfig(format), /* isMutable= */ false);
      if (bitmap == null) {
        return false;
      }
      try {
        ByteBuffer planeBuffer = dstImage.getPlanes()[0].getBuffer();
        planeBuffer.rewind();
        bitmap.copyPixelsToBuffer(planeBuffer);
        return true;
      } finally {
        bitmap.recycle();
      }
    } finally {
      wrappedBitmap.recycle();
    }
  }

  /**
   * Returns whether backup frame restoration across surface recreation is supported for the given
   * {@code pixelFormat}.
   *
   * <p>Only RGBA formats ({@link HardwareBuffer#RGBA_8888}, {@link HardwareBuffer#RGBA_1010102},
   * and {@link HardwareBuffer#RGBA_FP16} when {@link #hardwareBufferNativeHelpers} is available)
   * are supported; YUV formats such as {@link ImageFormat#YV12} and {@link
   * HardwareBuffer#YCBCR_P010} are not supported.
   */
  @RequiresApi(28)
  private boolean isBackupFrameRestorationSupported(int pixelFormat) {
    return pixelFormat == HardwareBuffer.RGBA_8888
        || pixelFormat == HardwareBuffer.RGBA_1010102
        || (hardwareBufferNativeHelpers != null && pixelFormat == HardwareBuffer.RGBA_FP16);
  }

  @GuardedBy("lock")
  private InternalImage dequeueInternalImage(boolean needsCopy) {
    Image image = checkNotNull(imageWriter).dequeueInputImage();
    return new InternalImage(image, checkNotNull(imageWriter), needsCopy);
  }

  @GuardedBy("lock")
  private void closeImageWriter() {
    if (imageWriter != null) {
      imageWriter.close();
      imageWriter = null;
    }
    unqueuedDequeuedImageCount = 0;
  }

  /**
   * Helper class that stores an {@link android.media.Image} along with the {@link
   * android.media.ImageWriter} it was dequeued from, whether an intermediate copy is needed to
   * write to the {@link android.media.Image}, and whether the {@link Image} has been consumed
   * (either queued to the {@link ImageWriter} or closed).
   */
  private static final class InternalImage {
    final Image image;
    final ImageWriter imageWriter;
    final boolean needsCopy;
    boolean isImageConsumed;

    InternalImage(Image image, ImageWriter imageWriter, boolean needsCopy) {
      this.image = image;
      this.imageWriter = imageWriter;
      this.needsCopy = needsCopy;
    }
  }

  @RequiresApi(26)
  private static Config getBitmapConfig(int imageFormat) {
    checkArgument(imageFormat == PixelFormat.RGBA_1010102 || imageFormat == PixelFormat.RGBA_8888);
    return imageFormat == PixelFormat.RGBA_1010102 && SDK_INT >= 33
        ? Config.RGBA_1010102
        : Config.ARGB_8888;
  }

  /**
   * Returns whether {@code format} is supported.
   *
   * <p>Below API 28, frames are written as {@link ImagePlanesFrame} through an {@link ImageWriter}
   * configured with {@link ImageFormat#YV12}, so only that resolved pixel format is supported.
   *
   * <p>PQ {@code SurfaceView} output is supported from API 33, and HLG output is supported from API
   * 34.
   *
   * <p>{@link HardwareBuffer#YCBCR_P010} is supported from API 33, and {@link
   * HardwareBuffer#RGBA_1010102} and {@link HardwareBuffer#RGBA_FP16} are supported from API 34.
   *
   * <p>Otherwise from API 28, the pixel format is forwarded to the {@link SurfaceHolder} and the
   * dequeued {@link HardwareBuffer}, so it is not constrained here.
   */
  @SuppressWarnings("InlinedApi")
  private static boolean isFormatSupported(Format format) {
    if (format.colorInfo == null || format.width <= 0 || format.height <= 0) {
      return false;
    }
    if (ColorInfo.isTransferHdr(format.colorInfo)
        && (format.colorInfo.colorTransfer == C.COLOR_TRANSFER_HLG ? SDK_INT < 34 : SDK_INT < 33)) {
      // PQ SurfaceView output is supported from API 33, but HLG output is supported from API 34.
      return false;
    }
    int pixelFormat = getPixelFormat(format);
    if (SDK_INT < 28) {
      return pixelFormat == ImageFormat.YV12;
    }
    if (pixelFormat == HardwareBuffer.YCBCR_P010) {
      return SDK_INT >= 33;
    }
    return SDK_INT >= 34
        || (pixelFormat != HardwareBuffer.RGBA_1010102 && pixelFormat != HardwareBuffer.RGBA_FP16);
  }

  @SuppressWarnings("InlinedApi")
  private static int getPixelFormat(Format format) {
    if (format.pixelFormat != Format.NO_VALUE) {
      return format.pixelFormat;
    }
    if (SDK_INT < 28) {
      return ImageFormat.YV12;
    }
    return ColorInfo.isTransferHdr(format.colorInfo)
        ? HardwareBuffer.RGBA_1010102
        : HardwareBuffer.RGBA_8888;
  }
}
