/*
 * Copyright 2025 The Android Open Source Project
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
package androidx.media3.transformer;

import static android.os.Build.VERSION.SDK_INT;
import static androidx.media3.transformer.TransformerUtil.END_OF_STREAM_ASYNC_FRAME;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;

import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.ImageFormat;
import android.graphics.PixelFormat;
import android.hardware.DataSpace;
import android.hardware.HardwareBuffer;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import androidx.annotation.GuardedBy;
import androidx.annotation.RequiresApi;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.HandlerExecutor;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.TimestampIterator;
import androidx.media3.common.util.Util;
import androidx.media3.common.video.AsyncFrame;
import androidx.media3.common.video.DefaultHardwareBufferFrame;
import androidx.media3.common.video.DefaultImagePlanesFrame;
import androidx.media3.common.video.Frame;
import androidx.media3.common.video.SyncFenceWrapper;
import androidx.media3.effect.HardwareBufferJniWrapper;
import androidx.media3.exoplayer.Renderer;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.jspecify.annotations.Nullable;

/** An adaptor between a sequence player and a {@link Consumer} of {@link AsyncFrame} instances. */
/* package */ final class SequenceFrameReader {

  /** A listener for events. */
  public interface Listener {
    /** Reports an error. */
    void onError(Exception cause);
  }

  /** A listener for renderer wakeup events. */
  public interface RendererWakeupListener {
    /**
     * Requests the {@link Renderer} to render some frames.
     *
     * @see Renderer.WakeupListener
     */
    void onWakeup();
  }

  /**
   * The maximum number of frames that can be in use by the downstream components.
   *
   * <p>Starting API 29, android_graphics_cts_MediaVulkanGpuTest verifies that 3 outstanding images
   * can be held by the consumer.
   *
   * <p>Prior to API 28, cts/ImageReaderDecoderTest verified that video decoders support only a
   * single outstanding image with the consumer. A single outstanding image makes double buffering
   * impossible.
   *
   * <p>Using 2 images seems to work on older API levels in our tests, and allows double buffering.
   */
  /* package */ static final int CAPACITY = SDK_INT >= 29 ? 3 : 2;

  private static final int DEFAULT_FRAME_RATE = 30;
  private static final String TAG = "SequenceFrameReader";
  private static final long RELEASE_TIMEOUT_MS = 2000;

  private final Composition composition;
  private final int sequenceIndex;
  private final Consumer<AsyncFrame> frameConsumer;
  private final int surfacePixelFormat;
  private final ImageReaderAdapter.Factory imageReaderAdapterFactory;
  private final Listener listener;
  private final HandlerWrapper listenerHandler;
  private final Handler playbackHandler;
  private final Executor playbackExecutor;
  private final FrameReaderImpl frameReaderImpl;

  // TODO: b/478781219 - Ensure this class is only accessed from a single thread.
  /**
   * Information about frames that are waiting to be output.
   *
   * <p>At most one frame from {@link InputSurface#queueFrame} can be pending at a time.
   *
   * <p>Multiple frames from {@link #outputBitmap} can be pending.
   */
  @GuardedBy("this")
  private final Queue<FrameInfo> pendingFrameInfo;

  @GuardedBy("this")
  private final List<RendererWakeupListener> rendererWakeupListenerList;

  /** All {@linkplain InputSurface input surfaces}. */
  @GuardedBy("this")
  private final List<InputSurface> inputSurfaces;

  private @Nullable Format lastFormat;
  private @MonotonicNonNull Format lastAdjustedFormat;

  @GuardedBy("this")
  private @Nullable BitmapToFrameConverter<?> bitmapToFrameConverter;

  // TODO: b/478781219 - Ensure this class is only accessed from a single thread.
  /** The number of frames that are currently in use by the downstream consumer. */
  @GuardedBy("this")
  private int framesInUse;

  @GuardedBy("this")
  private boolean isReleased;

  private SequenceFrameReader(Builder builder) {
    checkState(builder.sequenceIndex >= 0);
    this.composition = checkNotNull(builder.composition);
    this.sequenceIndex = builder.sequenceIndex;
    this.frameConsumer = checkNotNull(builder.frameConsumer);
    this.imageReaderAdapterFactory = checkNotNull(builder.imageReaderAdapterFactory);
    this.listener = checkNotNull(builder.listener);
    this.listenerHandler = checkNotNull(builder.listenerHandler);
    playbackHandler = new Handler(checkNotNull(builder.playbackLooper));
    playbackExecutor =
        new HandlerExecutor(playbackHandler, e -> listenerHandler.post(() -> listener.onError(e)));
    rendererWakeupListenerList = new ArrayList<>();
    pendingFrameInfo = new ArrayDeque<>();
    inputSurfaces = new ArrayList<>();
    HardwareBufferJniWrapper hardwareBufferJniWrapper =
        checkNotNull(builder.hardwareBufferJniWrapper);
    frameReaderImpl =
        SDK_INT >= 28
            ? new HardwareBufferFrameReaderImpl(hardwareBufferJniWrapper)
            : new ImagePlanesFrameReaderImpl();
    surfacePixelFormat =
        builder.surfacePixelFormat != Format.NO_VALUE
            ? builder.surfacePixelFormat
            : frameReaderImpl.getSurfacePixelFormat();
    checkState(SDK_INT >= 28 || surfacePixelFormat == ImageFormat.YUV_420_888);
  }

  /**
   * Creates a new {@link InputSurface}, which can be used to produce frames into.
   *
   * <p>Frames from all input surfaces are forwarded downstream in the order they are queued. Using
   * a separate input surface per producer means the producers never need to hand over a surface.
   */
  InputSurface createInputSurface() {
    synchronized (this) {
      checkState(!isReleased);
      InputSurface inputSurface = new InputSurface();
      inputSurfaces.add(inputSurface);
      return inputSurface;
    }
  }

  /**
   * Repeats a {@link Bitmap} to the downstream consumer, using timestamps from the {@code
   * timestampIterator}.
   *
   * @param bitmap The {@link Bitmap} to be repeated.
   * @param timestampIterator The {@link TimestampIterator} that provides the presentation
   *     timestamps of the frames to output.
   * @param sequenceOffsetUs The offset to add to the timestamps generated by the {@link
   *     TimestampIterator} to compute the sequence-relative presentation time, in microseconds.
   *     This is typically the cumulative duration of all preceding media items in the sequence.
   * @param indexOfItem The position of the edited media item in the sequence.
   */
  // TODO: b/319484746 - Move Bitmap repeating into the Renderer when ImageRenderer takes positionUs
  // into account.
  void outputBitmap(
      Bitmap bitmap, TimestampIterator timestampIterator, long sequenceOffsetUs, int indexOfItem) {
    synchronized (this) {
      if (isReleased) {
        return;
      }
      Format format =
          frameReaderImpl.decorateBitmapFrameFormat(
              bitmap,
              new Format.Builder()
                  .setSampleMimeType(MimeTypes.IMAGE_RAW)
                  .setWidth(bitmap.getWidth())
                  .setHeight(bitmap.getHeight())
                  .setColorInfo(resolveColorInfoFromBitmap(bitmap))
                  .setFrameRate(/* frameRate= */ DEFAULT_FRAME_RATE)
                  .build());
      pendingFrameInfo.add(
          FrameInfo.createForBitmap(
              bitmap, timestampIterator, sequenceOffsetUs, indexOfItem, format));
      maybeOutputPendingBitmaps();
    }
  }

  /**
   * Tries to read a frame from the {@linkplain InputSurface input surfaces}. Forwards the frame
   * downstream, if a new frame was available.
   */
  void pollImage() {
    synchronized (this) {
      if (isReleased || framesInUse >= CAPACITY) {
        return;
      }
      @Nullable InputSurface imageInputSurface = null;
      @Nullable ImageAdapter image = null;
      for (int i = 0; i < inputSurfaces.size(); i++) {
        imageInputSurface = inputSurfaces.get(i);
        image = imageInputSurface.acquireNextImage();
        if (image != null) {
          break;
        }
      }
      if (image == null) {
        return;
      }
      InputSurface inputSurface = checkNotNull(imageInputSurface);
      // Increment the framesInUse count before dequeueing pendingFrameInfo, to ensure only up to
      // CAPACITY images are queued.
      framesInUse++;
      @Nullable FrameInfo frameInfo = pendingFrameInfo.poll();
      // If the SequenceFrameReader is flushed after queueFrameViaSurface is called, but before
      // onImageAvailable, then when onImageAvailable is called there will be no matching
      // pendingFrameInfo. Ignore Images with no matching pendingFrameInfo to avoid crashing in
      // this scenario.
      if (frameInfo == null) {
        framesInUse--;
        try {
          image.close();
        } finally {
          inputSurface.onImageClosed();
        }
        return;
      }
      try {
        long itemPresentationTimeUs = frameInfo.itemPresentationTimeUs;
        long sequenceOffsetUs = frameInfo.sequenceOffsetUs;
        int indexOfItem = frameInfo.itemIndex;
        checkState(
            image.getTimestampNs() == itemPresentationTimeUs * 1000,
            "%s != %s",
            image.getTimestampNs(),
            itemPresentationTimeUs * 1000);

        frameConsumer.accept(
            frameReaderImpl.createAsyncFrameFromImage(
                image,
                inputSurface,
                itemPresentationTimeUs,
                sequenceOffsetUs,
                indexOfItem,
                frameInfo.format,
                frameInfo.additionalMetadata));
      } catch (RuntimeException e) {
        framesInUse--;
        try {
          image.close();
        } finally {
          inputSurface.onImageClosed();
        }
        throw e;
      }
      maybeOutputPendingBitmaps();
      maybeWakeupVideoRenderer();
    }
  }

  /**
   * Forwards a {@link TransformerUtil#END_OF_STREAM_ASYNC_FRAME} to the downstream consumer after
   * all pending frames have been forwarded.
   */
  void queueEndOfStream() {
    synchronized (this) {
      if (isReleased) {
        return;
      }
      pendingFrameInfo.add(FrameInfo.END_OF_STREAM);
      maybeOutputPendingBitmaps();
    }
  }

  /**
   * Registers a listener to receive wakeup events from the frame reader.
   *
   * @param rendererWakeupListener The listener to register.
   */
  void addRendererWakeupListener(RendererWakeupListener rendererWakeupListener) {
    synchronized (this) {
      if (isReleased) {
        return;
      }
      rendererWakeupListenerList.add(rendererWakeupListener);
    }
  }

  /**
   * Unregisters a listener registered through {@link
   * #addRendererWakeupListener(RendererWakeupListener)}. The listener will no longer receive
   * events.
   *
   * @param rendererWakeupListener The listener to unregister.
   */
  void removeRendererWakeupListener(RendererWakeupListener rendererWakeupListener) {
    synchronized (this) {
      rendererWakeupListenerList.remove(rendererWakeupListener);
    }
  }

  /** Clears all pending frames. */
  void flush() {
    synchronized (this) {
      pendingFrameInfo.clear();
      if (bitmapToFrameConverter != null) {
        bitmapToFrameConverter.flush();
      }
    }
  }

  /** Releases any resources. */
  void release() {
    ImmutableList<InputSurface> inputSurfacesToRelease;
    @Nullable BitmapToFrameConverter<?> converterToClose;
    synchronized (this) {
      isReleased = true;
      pendingFrameInfo.clear();
      rendererWakeupListenerList.clear();
      inputSurfacesToRelease = ImmutableList.copyOf(inputSurfaces);
      inputSurfaces.clear();
      converterToClose = bitmapToFrameConverter;
      bitmapToFrameConverter = null;
    }
    for (int i = 0; i < inputSurfacesToRelease.size(); i++) {
      inputSurfacesToRelease.get(i).release();
    }
    if (converterToClose != null) {
      converterToClose.close();
    }
  }

  /**
   * Returns the provided {@link Format} decorated with {@link ColorInfo} and
   * implementation-specific fields.
   */
  private Format getAdjustedFormat(Format format) {
    if (format.equals(lastFormat)) {
      return checkNotNull(lastAdjustedFormat);
    }
    lastFormat = format;
    Format adjustedFormat =
        format
            .buildUpon()
            .setColorInfo(
                format.colorInfo == null || !format.colorInfo.isDataSpaceValid()
                    ? ColorInfo.SDR_BT709_LIMITED
                    : format.colorInfo)
            .build();
    lastAdjustedFormat = frameReaderImpl.decorateSurfaceFrameFormat(adjustedFormat);
    return lastAdjustedFormat;
  }

  private void maybeOutputPendingBitmaps() {
    synchronized (this) {
      @Nullable FrameInfo frameInfo = pendingFrameInfo.peek();
      while (!isReleased
          && framesInUse < CAPACITY
          && frameInfo != null
          && frameInfo.timestampIterator != null) {
        if (!frameInfo.timestampIterator.hasNext()) {
          pendingFrameInfo.remove();
          frameInfo = pendingFrameInfo.peek();
          continue;
        }

        long itemPresentationTimeUs = frameInfo.timestampIterator.next();
        long sequenceOffsetUs = frameInfo.sequenceOffsetUs;
        AsyncFrame asyncFrame =
            createAsyncFrameFromBitmap(
                checkNotNull(frameInfo.bitmap),
                itemPresentationTimeUs,
                sequenceOffsetUs,
                frameInfo.itemIndex,
                frameInfo.format);
        framesInUse++;
        frameConsumer.accept(asyncFrame);
        frameInfo = pendingFrameInfo.peek();
      }
      maybeOutputEndOfStream();
    }
  }

  private void maybeOutputEndOfStream() {
    synchronized (this) {
      @Nullable FrameInfo frameInfo = pendingFrameInfo.peek();
      while (!isReleased && frameInfo == FrameInfo.END_OF_STREAM) {
        pendingFrameInfo.remove();
        frameConsumer.accept(END_OF_STREAM_ASYNC_FRAME);
        frameInfo = pendingFrameInfo.peek();
      }
    }
  }

  @GuardedBy("this")
  private BitmapToFrameConverter<?> getOrCreateBitmapToFrameConverter() {
    if (bitmapToFrameConverter == null) {
      bitmapToFrameConverter = frameReaderImpl.createBitmapToFrameConverter();
    }
    return bitmapToFrameConverter;
  }

  @GuardedBy("this")
  private AsyncFrame createAsyncFrameFromBitmap(
      Bitmap bitmap, long presentationTimeUs, long sequenceOffsetUs, int itemIndex, Format format) {
    // TODO: b/449956936 - Copy the Bitmap into a HardwareBuffer using NDK on earlier API levels.
    Frame frame =
        getOrCreateBitmapToFrameConverter()
            .convert(
                bitmap,
                /* contentTimeUs= */ presentationTimeUs + sequenceOffsetUs,
                resolveFrameFormat(format),
                createFrameMetadata(
                    presentationTimeUs, itemIndex, /* additionalMetadata= */ ImmutableMap.of()),
                playbackExecutor,
                /* onFrameReleased= */ this::releaseFrame);
    return new AsyncFrame(frame, /* acquireFence= */ null);
  }

  private static Format resolveFrameFormat(Format format) {
    // COLOR_TRANSFER_SRGB may not be supported by the encoder or display, but is equivalent to
    // COLOR_TRANSFER_SDR on Android which is widely supported.
    if (format.colorInfo != null
        && format.colorInfo.colorTransfer == C.COLOR_TRANSFER_SRGB
        && !Objects.equals(format.sampleMimeType, MimeTypes.IMAGE_JPEG_R)) {
      ColorInfo adjustedColorInfo =
          format.colorInfo.buildUpon().setColorTransfer(C.COLOR_TRANSFER_SDR).build();
      format = format.buildUpon().setColorInfo(adjustedColorInfo).build();
    }
    return format;
  }

  @SuppressWarnings("deprecation") // Uses deprecated CompositionFrameMetadata.
  private ImmutableMap<String, Object> createFrameMetadata(
      long presentationTimeUs, int itemIndex, ImmutableMap<String, Object> additionalMetadata) {
    CompositionFrameMetadata compositionFrameMetadata =
        new CompositionFrameMetadata(composition, sequenceIndex, itemIndex);
    return ImmutableMap.<String, Object>builder()
        .put(Frame.KEY_PRESENTATION_TIME_US, presentationTimeUs)
        .put(CompositionFrameMetadata.KEY_COMPOSITION_FRAME_METADATA, compositionFrameMetadata)
        .putAll(CompositionFrameMetadata.asFrameMetadata(compositionFrameMetadata))
        .putAll(additionalMetadata)
        .buildOrThrow();
  }

  private void releaseFrame(@Nullable SyncFenceWrapper releaseFence) {
    awaitAndCloseReleaseFence(releaseFence);
    synchronized (this) {
      framesInUse--;
    }
    maybeOutputPendingBitmaps();
    maybeWakeupVideoRenderer();
  }

  private void releaseFrame(
      @Nullable SyncFenceWrapper releaseFence, ImageAdapter image, InputSurface inputSurface) {
    awaitAndCloseReleaseFence(releaseFence);
    try {
      synchronized (this) {
        framesInUse--;
        image.close();
      }
    } finally {
      inputSurface.onImageClosed();
    }
    maybeOutputPendingBitmaps();
    maybeWakeupVideoRenderer();
  }

  @RequiresApi(28)
  private void releaseFrame(
      @Nullable SyncFenceWrapper releaseFence,
      ImageAdapter image,
      InputSurface inputSurface,
      HardwareBuffer hardwareBuffer) {
    awaitAndCloseReleaseFence(releaseFence);
    try {
      synchronized (this) {
        framesInUse--;
        try {
          hardwareBuffer.close();
        } finally {
          image.close();
        }
      }
    } finally {
      inputSurface.onImageClosed();
    }
    maybeOutputPendingBitmaps();
    maybeWakeupVideoRenderer();
  }

  private static void awaitAndCloseReleaseFence(@Nullable SyncFenceWrapper releaseFence) {
    if (releaseFence != null) {
      // TODO: b/475744934 - Use the NDK to set the fence on the Image.
      if (!releaseFence.awaitMs(RELEASE_TIMEOUT_MS)) {
        Log.w(TAG, "Timed out waiting for release fence to signal.");
      }
      releaseFence.close();
    }
  }

  private void maybeWakeupVideoRenderer() {
    synchronized (this) {
      if (isReleased) {
        return;
      }
      for (int i = 0; i < rendererWakeupListenerList.size(); i++) {
        rendererWakeupListenerList.get(i).onWakeup();
      }
    }
  }

  private static ColorInfo resolveColorInfoFromBitmap(Bitmap bitmap) {
    if (SDK_INT >= 33) {
      return Api33.resolveColorInfoFromBitmap(bitmap);
    }
    return ColorInfo.SRGB_BT709_FULL;
  }

  /** A builder for {@link SequenceFrameReader} instances. */
  /* package */ static final class Builder {

    private @MonotonicNonNull Composition composition;
    private int sequenceIndex;
    private @MonotonicNonNull Consumer<AsyncFrame> frameConsumer;
    private @MonotonicNonNull Looper playbackLooper;
    private @MonotonicNonNull Listener listener;
    private @MonotonicNonNull HandlerWrapper listenerHandler;
    private @MonotonicNonNull HardwareBufferJniWrapper hardwareBufferJniWrapper;
    private ImageReaderAdapter.@MonotonicNonNull Factory imageReaderAdapterFactory;
    private int surfacePixelFormat;

    /** Creates a builder. */
    /* package */ Builder() {
      sequenceIndex = C.INDEX_UNSET;
      surfacePixelFormat = Format.NO_VALUE;
    }

    /** Sets the {@link Composition} for which this reader produces frames. */
    @CanIgnoreReturnValue
    public Builder setComposition(Composition composition) {
      this.composition = composition;
      return this;
    }

    /** Sets the index of the {@link EditedMediaItemSequence} in the composition. */
    @CanIgnoreReturnValue
    public Builder setSequenceIndex(int sequenceIndex) {
      this.sequenceIndex = sequenceIndex;
      return this;
    }

    /** Sets the downstream {@link Consumer} of frames. */
    @CanIgnoreReturnValue
    public Builder setFrameConsumer(Consumer<AsyncFrame> frameConsumer) {
      this.frameConsumer = frameConsumer;
      return this;
    }

    /** Sets the {@link Looper} associated with the playback thread. */
    @CanIgnoreReturnValue
    public Builder setPlaybackLooper(Looper playbackLooper) {
      this.playbackLooper = playbackLooper;
      return this;
    }

    /**
     * Sets the {@link Listener} and the {@link HandlerWrapper} on which its callbacks are
     * dispatched.
     */
    @CanIgnoreReturnValue
    public Builder setListener(Listener listener, HandlerWrapper listenerHandler) {
      this.listener = listener;
      this.listenerHandler = listenerHandler;
      return this;
    }

    /**
     * Sets the {@link HardwareBufferJniWrapper} used to convert software bitmaps to hardware
     * buffers.
     */
    @CanIgnoreReturnValue
    public Builder setHardwareBufferJniWrapper(HardwareBufferJniWrapper hardwareBufferJniWrapper) {
      this.hardwareBufferJniWrapper = hardwareBufferJniWrapper;
      return this;
    }

    /**
     * Sets the {@link ImageReaderAdapter.Factory} used to create internal {@link
     * ImageReaderAdapter} instances.
     */
    @CanIgnoreReturnValue
    public Builder setImageReaderAdapterFactory(
        ImageReaderAdapter.Factory imageReaderAdapterFactory) {
      this.imageReaderAdapterFactory = imageReaderAdapterFactory;
      return this;
    }

    /**
     * Sets the pixel format used by the {@linkplain InputSurface input surfaces}.
     *
     * <p>The default is {@link ImageFormat#PRIVATE} on API 28+ and {@link ImageFormat#YUV_420_888}
     * below API 28.
     *
     * <p>Below API 28, only {@link ImageFormat#YUV_420_888} is supported. Some producers override
     * this format, but the behavior is device-specific.
     */
    @VisibleForTesting
    @CanIgnoreReturnValue
    public Builder setSurfacePixelFormat(int surfacePixelFormat) {
      this.surfacePixelFormat = surfacePixelFormat;
      return this;
    }

    /**
     * Builds a {@link SequenceFrameReader} instance.
     *
     * <p>{@link #setComposition}, {@link #setSequenceIndex}, {@link #setFrameConsumer}, {@link
     * #setPlaybackLooper}, {@link #setListener}, {@link #setHardwareBufferJniWrapper}, and {@link
     * #setImageReaderAdapterFactory} must be called before building.
     */
    public SequenceFrameReader build() {
      return new SequenceFrameReader(this);
    }
  }

  /** A {@link Surface} that a single producer, such as a decoder, renders frames into. */
  /* package */ final class InputSurface {
    private final ImageReaderAdapter imageReader;
    private final Surface surface;

    @GuardedBy("SequenceFrameReader.this")
    private int acquiredImageCount;

    @GuardedBy("SequenceFrameReader.this")
    private boolean isReleased;

    private InputSurface() {
      // The width and height are sensible defaults for tests and are typically ignored when
      // writing from MediaCodec.
      imageReader =
          imageReaderAdapterFactory.create(
              /* width= */ 640,
              /* height= */ 360,
              surfacePixelFormat,
              /* maxImages= */ CAPACITY,
              frameReaderImpl.getSurfaceUsageFlags());
      imageReader.setOnImageAvailableListener(
          reader -> {
            try {
              pollImage();
            } catch (RuntimeException e) {
              listenerHandler.post(() -> listener.onError(e));
            }
          },
          playbackHandler);
      surface = imageReader.getSurface();
    }

    /** Returns the {@link Surface} to render frames into. */
    Surface getSurface() {
      return surface;
    }

    /** Returns whether the frame reader can accept another frame via this input surface. */
    boolean canAcceptFrame() {
      // Prior to API 29 MediaCodec drops frames when outputting to a Surface. Do not allow multiple
      // frames to be pending over the ImageReader Surface simultaneously. See
      // https://developer.android.com/reference/android/media/MediaCodec#using-an-output-surface
      // Even after API 29, some devices still drop frames on the Surface. See
      // https://github.com/androidx/media/blob/7cc1056f840ce226598d3b990d4a6f7cd17e2831/libraries/common/src/main/java/androidx/media3/common/util/Util.java#L3651
      synchronized (SequenceFrameReader.this) {
        if (SequenceFrameReader.this.isReleased || isReleased || !pendingFrameInfo.isEmpty()) {
          return false;
        }
        return framesInUse < CAPACITY;
      }
    }

    /**
     * Signals that a frame will be sent via this input surface.
     *
     * <p>This method must be called prior to {@linkplain
     * android.media.MediaCodec#releaseOutputBuffer releasing} the frame to the {@linkplain
     * #getSurface() surface}.
     *
     * @param presentationTimeUs The presentation time of the frame relative to the start of the
     *     media item it belongs to, in microseconds.
     * @param sequenceOffsetUs The offset to add to {@code presentationTimeUs} to compute the
     *     sequence-relative presentation time, in microseconds. This is typically the cumulative
     *     duration of all preceding media items in the sequence.
     * @param indexOfItem The position of the edited media item in the sequence.
     * @param format The {@link Format} of the edited media item.
     * @param additionalMetadata Metadata to add to the {@linkplain Frame#getMetadata() metadata} of
     *     the output frame.
     */
    void queueFrame(
        long presentationTimeUs,
        long sequenceOffsetUs,
        int indexOfItem,
        Format format,
        ImmutableMap<String, Object> additionalMetadata) {
      synchronized (SequenceFrameReader.this) {
        if (SequenceFrameReader.this.isReleased || isReleased) {
          return;
        }
        pendingFrameInfo.add(
            FrameInfo.createForSurface(
                presentationTimeUs,
                sequenceOffsetUs,
                indexOfItem,
                getAdjustedFormat(format),
                additionalMetadata));
      }
      imageReader.notifyFrameQueued(presentationTimeUs);
    }

    /** Acquires the next available image from this input surface, if any. */
    @Nullable ImageAdapter acquireNextImage() {
      synchronized (SequenceFrameReader.this) {
        @Nullable ImageAdapter image = imageReader.acquireNextImage();
        if (image != null) {
          acquiredImageCount++;
        }
        return image;
      }
    }

    /** Notifies this input surface that a previously acquired image has been closed. */
    void onImageClosed() {
      boolean shouldCloseImageReader;
      synchronized (SequenceFrameReader.this) {
        checkState(acquiredImageCount > 0);
        acquiredImageCount--;
        shouldCloseImageReader = isReleased && acquiredImageCount == 0;
      }
      if (shouldCloseImageReader) {
        imageReader.close();
      }
    }

    /**
     * Releases this input surface, closing its image reader once all acquired images are closed.
     */
    void release() {
      boolean shouldCloseImageReader;
      synchronized (SequenceFrameReader.this) {
        if (isReleased) {
          return;
        }
        isReleased = true;
        inputSurfaces.remove(this);
        shouldCloseImageReader = acquiredImageCount == 0;
      }
      surface.release();
      if (shouldCloseImageReader) {
        imageReader.close();
      }
    }
  }

  /** Frame-type-specific implementation of {@link SequenceFrameReader} operations. */
  private interface FrameReaderImpl {
    /** Returns the pixel format for {@linkplain InputSurface input surfaces}. */
    int getSurfacePixelFormat();

    /** Returns the {@link HardwareBuffer} usage flags for {@link ImageReaderAdapter} creation. */
    default long getSurfaceUsageFlags() {
      return 0;
    }

    /** Decorates the output frame {@link Format} for frames queued via an {@link InputSurface}. */
    default Format decorateSurfaceFrameFormat(Format format) {
      return format;
    }

    /** Decorates the output frame {@link Format} for {@code bitmap}. */
    Format decorateBitmapFrameFormat(Bitmap bitmap, Format format);

    /** Creates an {@link AsyncFrame} from an acquired {@link ImageAdapter}. */
    AsyncFrame createAsyncFrameFromImage(
        ImageAdapter image,
        InputSurface inputSurface,
        long presentationTimeUs,
        long sequenceOffsetUs,
        int indexOfItem,
        Format format,
        ImmutableMap<String, Object> additionalMetadata);

    /** Creates a {@link BitmapToFrameConverter} for converting {@link Bitmap}s into frames. */
    BitmapToFrameConverter<?> createBitmapToFrameConverter();
  }

  /** Implementation of {@link FrameReaderImpl} backed by {@link HardwareBuffer}. */
  @RequiresApi(28)
  private final class HardwareBufferFrameReaderImpl implements FrameReaderImpl {

    private final HardwareBufferJniWrapper hardwareBufferJniWrapper;

    private HardwareBufferFrameReaderImpl(HardwareBufferJniWrapper hardwareBufferJniWrapper) {
      this.hardwareBufferJniWrapper = hardwareBufferJniWrapper;
    }

    @Override
    public int getSurfacePixelFormat() {
      return ImageFormat.PRIVATE;
    }

    @Override
    public long getSurfaceUsageFlags() {
      return SDK_INT >= 29 ? HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE : 0;
    }

    @Override
    public Format decorateBitmapFrameFormat(Bitmap bitmap, Format format) {
      if (SDK_INT >= 34 && Api34.hasGainmap(bitmap)) {
        return format.buildUpon().setSampleMimeType(MimeTypes.IMAGE_JPEG_R).build();
      }
      return format;
    }

    @Override
    public AsyncFrame createAsyncFrameFromImage(
        ImageAdapter image,
        InputSurface inputSurface,
        long presentationTimeUs,
        long sequenceOffsetUs,
        int indexOfItem,
        Format format,
        ImmutableMap<String, Object> additionalMetadata) {
      // TODO(b/449956936): Add support for HardwareBuffer on API 26 using Media NDK methods such
      // as AImage_getHardwareBuffer.
      HardwareBuffer hardwareBuffer = checkNotNull(image.getHardwareBuffer());
      checkState(!hardwareBuffer.isClosed());
      DefaultHardwareBufferFrame frame =
          new DefaultHardwareBufferFrame.Builder(
                  hardwareBuffer,
                  playbackExecutor,
                  /* releaseCallback= */ releaseFence ->
                      releaseFrame(releaseFence, image, inputSurface, hardwareBuffer))
              .setContentTimeUs(presentationTimeUs + sequenceOffsetUs)
              .setMetadata(createFrameMetadata(presentationTimeUs, indexOfItem, additionalMetadata))
              .setFormat(resolveFrameFormat(format))
              .setInternalImage(image.getInternalImage())
              .build();
      return new AsyncFrame(frame, /* acquireFence= */ null);
    }

    @Override
    public BitmapToFrameConverter<?> createBitmapToFrameConverter() {
      return new BitmapToHardwareBufferConverter(
          hardwareBufferJniWrapper,
          /* internalExecutor= */ Util.newSingleThreadExecutor(
              "BitmapToHardwareBufferConverter::Thread"),
          /* errorExecutor= */ playbackExecutor,
          /* errorCallback= */ listener::onError);
    }
  }

  /** Implementation of {@link FrameReaderImpl} backed by {@link DefaultImagePlanesFrame}. */
  private final class ImagePlanesFrameReaderImpl implements FrameReaderImpl {

    @Override
    public int getSurfacePixelFormat() {
      return ImageFormat.YUV_420_888;
    }

    @Override
    public Format decorateSurfaceFrameFormat(Format format) {
      return format.buildUpon().setPixelFormat(ImageFormat.YUV_420_888).build();
    }

    @Override
    public Format decorateBitmapFrameFormat(Bitmap bitmap, Format format) {
      // TODO(b/582230137): Investigate whether non-ARGB_8888 Bitmap configs need to be supported.
      checkArgument(bitmap.getConfig() == Bitmap.Config.ARGB_8888);
      return format.buildUpon().setPixelFormat(PixelFormat.RGBA_8888).build();
    }

    @Override
    public AsyncFrame createAsyncFrameFromImage(
        ImageAdapter image,
        InputSurface inputSurface,
        long presentationTimeUs,
        long sequenceOffsetUs,
        int indexOfItem,
        Format format,
        ImmutableMap<String, Object> additionalMetadata) {
      DefaultImagePlanesFrame frame =
          new DefaultImagePlanesFrame.Builder(
                  image.getPlanes(),
                  resolveFrameFormat(format),
                  playbackExecutor,
                  /* releaseCallback= */ releaseFence ->
                      releaseFrame(releaseFence, image, inputSurface))
              .setContentTimeUs(presentationTimeUs + sequenceOffsetUs)
              .setMetadata(createFrameMetadata(presentationTimeUs, indexOfItem, additionalMetadata))
              .setInternalImage(image.getInternalImage())
              .build();
      return new AsyncFrame(frame, /* acquireFence= */ null);
    }

    @Override
    public BitmapToFrameConverter<?> createBitmapToFrameConverter() {
      return new BitmapToImagePlanesConverter();
    }
  }

  private static final class FrameInfo {

    /** A {@link FrameInfo} marking that the sequence has ended. */
    private static final FrameInfo END_OF_STREAM =
        new FrameInfo(
            null,
            null,
            /* itemPresentationTimeUs= */ C.TIME_END_OF_SOURCE,
            /* sequenceOffsetUs= */ 0,
            /* itemIndex= */ C.INDEX_UNSET,
            /* format= */ new Format.Builder().build(),
            /* additionalMetadata= */ ImmutableMap.of());

    /**
     * The pending frame {@link Bitmap}, or {@code null} if the frame will be output via {@link
     * InputSurface#getSurface()}.
     */
    final @Nullable Bitmap bitmap;

    /**
     * The pending frame timestamps, or {@code null} if the frame will be output via {@link
     * InputSurface#getSurface()}.
     */
    final @Nullable TimestampIterator timestampIterator;

    final Format format;
    final long itemPresentationTimeUs;
    final long sequenceOffsetUs;
    final int itemIndex;

    /** Metadata to add to the metadata of the output frame. */
    final ImmutableMap<String, Object> additionalMetadata;

    static FrameInfo createForBitmap(
        Bitmap bitmap,
        TimestampIterator timestampIterator,
        long sequenceOffsetUs,
        int itemIndex,
        Format format) {
      return new FrameInfo(
          bitmap,
          timestampIterator,
          C.TIME_UNSET,
          sequenceOffsetUs,
          itemIndex,
          format,
          /* additionalMetadata= */ ImmutableMap.of());
    }

    static FrameInfo createForSurface(
        long itemPresentationTimeUs,
        long sequenceOffsetUs,
        int itemIndex,
        Format format,
        ImmutableMap<String, Object> additionalMetadata) {
      return new FrameInfo(
          null,
          null,
          itemPresentationTimeUs,
          sequenceOffsetUs,
          itemIndex,
          format,
          additionalMetadata);
    }

    private FrameInfo(
        @Nullable Bitmap bitmap,
        @Nullable TimestampIterator timestampIterator,
        long itemPresentationTimeUs,
        long sequenceOffsetUs,
        int itemIndex,
        Format format,
        ImmutableMap<String, Object> additionalMetadata) {
      this.bitmap = bitmap;
      this.timestampIterator = timestampIterator;
      this.itemPresentationTimeUs = itemPresentationTimeUs;
      this.sequenceOffsetUs = sequenceOffsetUs;
      this.itemIndex = itemIndex;
      this.format = format;
      this.additionalMetadata = additionalMetadata;
    }
  }

  @RequiresApi(33)
  private static final class Api33 {
    private static final ColorInfo BT2020_HLG_FULL =
        new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorRange(C.COLOR_RANGE_FULL)
            .setColorTransfer(C.COLOR_TRANSFER_HLG)
            .build();

    private static final ColorInfo BT2020_PQ_FULL =
        new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorRange(C.COLOR_RANGE_FULL)
            .setColorTransfer(C.COLOR_TRANSFER_ST2084)
            .build();

    private static ColorInfo resolveColorInfoFromBitmap(Bitmap bitmap) {
      ColorSpace colorSpace = bitmap.getColorSpace();
      if (colorSpace != null) {
        return dataSpaceToColorInfo(colorSpace.getDataSpace());
      }
      return ColorInfo.SRGB_BT709_FULL;
    }

    private static ColorInfo dataSpaceToColorInfo(int dataSpace) {
      switch (dataSpace) {
        case DataSpace.STANDARD_BT2020 | DataSpace.TRANSFER_HLG | DataSpace.RANGE_FULL:
          return BT2020_HLG_FULL;
        case DataSpace.STANDARD_BT2020 | DataSpace.TRANSFER_ST2084 | DataSpace.RANGE_FULL:
          return BT2020_PQ_FULL;
        default:
          return ColorInfo.SRGB_BT709_FULL;
      }
    }
  }

  @RequiresApi(34)
  private static final class Api34 {
    private static boolean hasGainmap(Bitmap bitmap) {
      return bitmap.hasGainmap();
    }
  }
}
