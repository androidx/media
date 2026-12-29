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

import static androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP;
import static androidx.media3.effect.FrameProcessorUtils.RGBA_8888_BYTES_PER_PIXEL;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;

import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import androidx.annotation.RestrictTo;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.video.AsyncFrame;
import androidx.media3.common.video.DefaultImagePlanesFrame;
import androidx.media3.common.video.DefaultImagePlanesFrame.DefaultPlane;
import androidx.media3.common.video.Frame;
import androidx.media3.common.video.FrameWriter;
import androidx.media3.common.video.ImagePlanesFrame;
import androidx.media3.common.video.ImagePlanesFrame.Plane;
import androidx.media3.common.video.SyncFenceWrapper;
import com.google.common.collect.ImmutableList;
import java.nio.ByteBuffer;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * A {@link FrameWriter} with capacity of one that converts input {@link Frame}s to {@link Bitmap}s.
 *
 * <p>Output bitmaps are {@link Bitmap.Config#ARGB_8888} SDR bitmaps, delivered to the provided
 * {@link Consumer} on its {@link Executor}. Configured dimensions must remain constant after the
 * first call to {@link #configure}.
 *
 * <p>Methods except {@link #getInfo()} and {@link #close()} must run on a single thread (which may
 * differ from the constructing thread). {@link #close()} may be called from any thread once no
 * other calls are in progress.
 */
@RestrictTo(LIBRARY_GROUP)
public final class BitmapFrameWriter implements FrameWriter {

  private static final long DEFAULT_FENCE_TIMEOUT_MS = 500;

  private final Executor bitmapConsumerExecutor;
  private final Consumer<Bitmap> bitmapConsumer;
  private final FrameWriter.Info info;
  private final long fenceTimeoutMs;
  private final FrameBackend frameBackend;
  private final AtomicReference<@Nullable Thread> callingThread;

  private @Nullable Format configuredFormat;
  private boolean hasCapacity;
  private @Nullable Runnable pendingWakeupTask;

  /**
   * Creates an instance.
   *
   * @param bitmapConsumerExecutor The {@link Executor} on which {@code bitmapConsumer} is invoked.
   * @param bitmapConsumer The {@link Consumer} receiving each output {@link Bitmap}.
   */
  public BitmapFrameWriter(Executor bitmapConsumerExecutor, Consumer<Bitmap> bitmapConsumer) {
    this(
        bitmapConsumerExecutor,
        bitmapConsumer,
        /* info= */ (format, usage) -> true,
        DEFAULT_FENCE_TIMEOUT_MS,
        new RgbaImagePlanesFrameBackend());
  }

  @VisibleForTesting
  /* package */ BitmapFrameWriter(
      Executor bitmapConsumerExecutor,
      Consumer<Bitmap> bitmapConsumer,
      FrameWriter.Info info,
      long fenceTimeoutMs,
      FrameBackend frameBackend) {
    this.bitmapConsumerExecutor = bitmapConsumerExecutor;
    this.bitmapConsumer = bitmapConsumer;
    this.info =
        (format, usage) ->
            format.width > 0
                && format.height > 0
                && frameBackend.isFormatSupported(format)
                && info.isSupported(format, usage);
    this.fenceTimeoutMs = fenceTimeoutMs;
    this.frameBackend = frameBackend;
    this.callingThread = new AtomicReference<>();
    this.hasCapacity = true;
  }

  @Override
  public Info getInfo() {
    return info;
  }

  /**
   * {@inheritDoc}
   *
   * <p>The buffer dimensions ({@link Format#width} and {@link Format#height}) must remain constant
   * after the first call to this method.
   */
  @Override
  public void configure(Format format, @Frame.Usage long usage) {
    verifyCallingThread();
    checkState(hasCapacity, "Cannot configure while a frame is dequeued");
    checkArgument(info.isSupported(format, usage));
    if (configuredFormat != null) {
      checkArgument(
          format.width == configuredFormat.width && format.height == configuredFormat.height,
          "Configured dimensions cannot change from %sx%s to %sx%s",
          configuredFormat.width,
          configuredFormat.height,
          format.width,
          format.height);
    }
    configuredFormat = format;
    frameBackend.configure(format);
  }

  @Override
  public @Nullable AsyncFrame dequeueInputFrame(Executor wakeupExecutor, Runnable wakeupListener) {
    verifyCallingThread();
    checkState(configuredFormat != null, "configure() must be called before dequeueInputFrame()");
    if (!hasCapacity) {
      pendingWakeupTask = () -> wakeupExecutor.execute(wakeupListener);
      return null;
    }
    hasCapacity = false;
    return new AsyncFrame(frameBackend.createFrame(configuredFormat), /* acquireFence= */ null);
  }

  @Override
  public void queueInputFrame(Frame frame, @Nullable SyncFenceWrapper writeCompleteFence) {
    verifyCallingThread();
    if (writeCompleteFence != null) {
      try {
        checkState(writeCompleteFence.awaitMs(fenceTimeoutMs), "Fence wait timeout");
      } finally {
        writeCompleteFence.close();
      }
    }
    Bitmap bitmap = frameBackend.createBitmap(frame);
    hasCapacity = true;
    bitmapConsumerExecutor.execute(/* command= */ () -> bitmapConsumer.accept(bitmap));
    @Nullable Runnable wakeupTask = pendingWakeupTask;
    pendingWakeupTask = null;
    if (wakeupTask != null) {
      wakeupTask.run();
    }
  }

  @Override
  public void signalEndOfStream() {
    verifyCallingThread();
  }

  @Override
  public void close() {
    configuredFormat = null;
    pendingWakeupTask = null;
    frameBackend.close();
  }

  /**
   * Returns whether {@link Format#pixelFormat} equals {@code pixelFormat} or is unset.
   *
   * <p>Callers can leave {@link Format#pixelFormat} unset ({@link Format#NO_VALUE}) when they have
   * no pixel-format constraint and do not need to know the {@link FrameWriter}'s default format,
   * letting it use its native format.
   */
  /* package */ static boolean hasPixelFormatOrUnset(Format format, int pixelFormat) {
    return format.pixelFormat == pixelFormat || format.pixelFormat == Format.NO_VALUE;
  }

  private void verifyCallingThread() {
    Thread expectedThread =
        checkNotNull(
            callingThread.updateAndGet(
                /* updateFunction= */ thread -> thread == null ? Thread.currentThread() : thread));
    checkState(
        Thread.currentThread() == expectedThread,
        "BitmapFrameWriter must be accessed on a single thread. Expected: %s, actual: %s",
        expectedThread.getName(),
        Thread.currentThread().getName());
  }

  /** Backend that manages frame allocation and converts rendered frames to {@link Bitmap}s. */
  /* package */ interface FrameBackend {
    /** Returns whether the given {@link Format} is supported by the backend. */
    boolean isFormatSupported(Format format);

    /** Configures the backend for the given {@link Format}. */
    default void configure(Format format) {}

    /** Creates a writable {@link Frame} for the configured format. */
    Frame createFrame(Format configuredFormat);

    /** Creates a {@link Bitmap} from the rendered {@code frame}. */
    Bitmap createBitmap(Frame frame);

    /** Releases any resources held by the backend. */
    default void close() {}
  }

  /** SDR {@link PixelFormat#RGBA_8888} backend reusing a single direct {@link ByteBuffer}. */
  /* package */ static final class RgbaImagePlanesFrameBackend implements FrameBackend {

    private @Nullable ByteBuffer buffer;
    private int rowStride;

    @Override
    public boolean isFormatSupported(Format format) {
      return !ColorInfo.isTransferHdr(format.colorInfo)
          && !ColorInfo.isWideColorGamut(format.colorInfo)
          && hasPixelFormatOrUnset(format, PixelFormat.RGBA_8888);
    }

    @Override
    public void configure(Format format) {
      if (buffer == null) {
        rowStride = format.width * RGBA_8888_BYTES_PER_PIXEL;
        buffer = ByteBuffer.allocateDirect(rowStride * format.height);
      }
    }

    @Override
    public Frame createFrame(Format configuredFormat) {
      ByteBuffer planeBuffer = checkNotNull(buffer);
      planeBuffer.clear();
      Plane plane =
          new DefaultPlane(planeBuffer, rowStride, /* pixelStride= */ RGBA_8888_BYTES_PER_PIXEL);
      Format frameFormat =
          configuredFormat.pixelFormat == Format.NO_VALUE
              ? configuredFormat.buildUpon().setPixelFormat(PixelFormat.RGBA_8888).build()
              : configuredFormat;
      return new DefaultImagePlanesFrame.Builder(ImmutableList.of(plane), frameFormat).build();
    }

    @Override
    public Bitmap createBitmap(Frame frame) {
      checkArgument(frame instanceof ImagePlanesFrame);
      ImagePlanesFrame imagePlanesFrame = (ImagePlanesFrame) frame;
      Format format = imagePlanesFrame.getFormat();
      checkArgument(format.pixelFormat == PixelFormat.RGBA_8888);
      Plane plane = imagePlanesFrame.getPlanes().get(0);
      checkArgument(plane.getRowStride() == rowStride);
      Bitmap bitmap = Bitmap.createBitmap(format.width, format.height, Bitmap.Config.ARGB_8888);
      bitmap.copyPixelsFromBuffer(plane.getBuffer().duplicate());
      return bitmap;
    }

    @Override
    public void close() {
      buffer = null;
      rowStride = 0;
    }
  }
}
