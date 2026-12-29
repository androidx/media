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

import static androidx.media3.test.utils.TestUtil.createSyncFence;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeTrue;

import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.graphics.PixelFormat;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.opengl.EGL14;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.os.Handler;
import android.os.HandlerThread;
import androidx.annotation.RequiresApi;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.ConditionVariable;
import androidx.media3.common.util.GlUtil;
import androidx.media3.common.util.Util;
import androidx.media3.effect.HardwareBufferJni;
import androidx.media3.test.utils.FakeHardwareBufferNativeHelpers;
import androidx.media3.test.utils.ImageReaderSurfaceHolder;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

// TODO: b/507446982 - Fix blocking dequeueInputFrame call and enable on API 28.
/** Instrumentation tests for {@link SurfaceHolderFrameWriter}. */
@RunWith(AndroidJUnit4.class)
public final class SurfaceHolderFrameWriterAndroidTest {

  private static final long TEST_TIMEOUT_MS = 5_000L;
  private static final int WIDTH = 640;
  private static final int HEIGHT = 480;

  private ImageReaderSurfaceHolder surfaceHolder;
  private FakeListener listener;
  private SurfaceHolderFrameWriter frameWriter;
  private ExecutorService surfaceHolderExecutor;
  private CapturingHardwareBufferNativeHelpers nativeHelpers;
  private HandlerThread callbackThread;
  private Handler callbackHandler;
  private final List<ReferenceCounter> framesToRelease = new ArrayList<>();

  @Before
  public void setUp() {
    callbackThread = new HandlerThread("SurfaceHolderCallbackThread");
    callbackThread.start();
    callbackHandler = new Handler(callbackThread.getLooper());
    surfaceHolder = new ImageReaderSurfaceHolder(callbackHandler);
    listener = new FakeListener();
    surfaceHolderExecutor = Util.newSingleThreadExecutor("SurfaceHolderThread");
    nativeHelpers = new CapturingHardwareBufferNativeHelpers();
    frameWriter =
        SurfaceHolderFrameWriter.create(
            surfaceHolder, surfaceHolderExecutor, listener, directExecutor(), nativeHelpers);
  }

  @After
  public void tearDown() {
    for (ReferenceCounter frame : framesToRelease) {
      frame.release(/* releaseFence= */ null);
    }
    framesToRelease.clear();
    // The frameWriter must be closed before the surfaceHolder it is using.
    if (frameWriter != null) {
      frameWriter.close();
    }
    if (surfaceHolder != null) {
      surfaceHolder.close();
    }
    if (surfaceHolderExecutor != null) {
      surfaceHolderExecutor.close();
    }
    if (callbackThread != null) {
      callbackThread.quitSafely();
    }
    assertThat(listener.lastException).isNull();
  }

  @Test
  public void configureThenDequeue_notifiesWakeupListener() throws Exception {
    AtomicReference<AsyncFrame> asyncFrameRef = new AtomicReference<>();
    CountDownLatch wakeupLatch = new CountDownLatch(1);
    ConditionVariable allowSurfaceHolderExecution = new ConditionVariable();
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    Future<?> unused =
        surfaceHolderExecutor.submit(() -> allowSurfaceHolderExecution.block(TEST_TIMEOUT_MS));

    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
    AsyncFrame asyncFrame =
        frameWriter.dequeueInputFrame(
            /* wakeupExecutor= */ directExecutor(),
            /* wakeupListener= */ () -> {
              asyncFrameRef.set(frameWriter.dequeueInputFrame(directExecutor(), () -> {}));
              wakeupLatch.countDown();
            });

    assertThat(asyncFrame).isNull();

    allowSurfaceHolderExecution.open();

    assertThat(wakeupLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
    asyncFrame = asyncFrameRef.get();
    assertThat(asyncFrame).isNotNull();
  }

  @Test
  @SdkSuppress(minSdkVersion = 28)
  public void dequeueInputFrame_onApi28AndAbove_returnsHardwareBufferMatchingFormatAndDimensions()
      throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);

    AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);

    HardwareBufferFrame frame = (HardwareBufferFrame) asyncFrame.frame;
    assertThat(frame.getFormat()).isEqualTo(format);
    assertThat(frame.getHardwareBuffer().getHeight()).isEqualTo(HEIGHT);
    assertThat(frame.getHardwareBuffer().getWidth()).isEqualTo(WIDTH);
    assertThat(frame.getHardwareBuffer().getFormat()).isEqualTo(HardwareBuffer.RGBA_8888);
  }

  @Test
  @SdkSuppress(maxSdkVersion = 27)
  public void dequeueInputFrame_belowApi28_returnsImagePlanesMatchingFormatAndDimensions()
      throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    Format expectedFormat = format.buildUpon().setPixelFormat(ImageFormat.YV12).build();
    frameWriter.configure(format, /* usage= */ 0);

    AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);

    ImagePlanesFrame frame = (ImagePlanesFrame) asyncFrame.frame;
    assertThat(frame.getFormat()).isEqualTo(expectedFormat);
    ImmutableList<ImagePlanesFrame.Plane> planes = frame.getPlanes();
    assertThat(planes).hasSize(3);

    ImagePlanesFrame.Plane yPlane = planes.get(0);
    assertThat(yPlane.getBuffer()).isNotNull();
    assertThat(yPlane.getRowStride()).isAtLeast(WIDTH);

    ImagePlanesFrame.Plane uPlane = planes.get(1);
    assertThat(uPlane.getBuffer()).isNotNull();
    assertThat(uPlane.getRowStride()).isAtLeast((WIDTH / 2) * uPlane.getPixelStride());

    ImagePlanesFrame.Plane vPlane = planes.get(2);
    assertThat(vPlane.getBuffer()).isNotNull();
    assertThat(vPlane.getRowStride()).isAtLeast((WIDTH / 2) * vPlane.getPixelStride());
  }

  @Test
  @SdkSuppress(minSdkVersion = 28)
  public void dequeueThenQueue_onApi28AndAbove_notifiesListener() throws Exception {
    long contentTimeUs = 100_000L;
    long displayTimeNs = Clock.DEFAULT.nanoTime();
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);

    AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);
    Frame outputFrame = createOutputFrame(asyncFrame.frame, displayTimeNs, contentTimeUs);
    frameWriter.queueInputFrame(outputFrame, /* writeCompleteFence= */ null);

    assertThat(listener.renderedLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
    assertThat(listener.lastPresentationTimeUs).isEqualTo(contentTimeUs);
    assertThat(listener.lastReleaseTimeNs).isEqualTo(displayTimeNs);
    assertThat(listener.lastFormat).isEqualTo(format);
  }

  @Test
  @SdkSuppress(maxSdkVersion = 27)
  public void dequeueThenQueue_belowApi28_notifiesListener() throws Exception {
    long contentTimeUs = 100_000L;
    long displayTimeNs = Clock.DEFAULT.nanoTime();
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    Format expectedFormat = format.buildUpon().setPixelFormat(ImageFormat.YV12).build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);

    AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);
    Frame outputFrame = createOutputFrame(asyncFrame.frame, displayTimeNs, contentTimeUs);
    frameWriter.queueInputFrame(outputFrame, /* writeCompleteFence= */ null);

    assertThat(listener.renderedLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
    assertThat(listener.lastPresentationTimeUs).isEqualTo(contentTimeUs);
    assertThat(listener.lastReleaseTimeNs).isEqualTo(displayTimeNs);
    assertThat(listener.lastFormat).isEqualTo(expectedFormat);
  }

  @Test
  @SdkSuppress(minSdkVersion = 29) // TODO(b/507446982): Enable on all APIs when issue is fixed.
  public void dequeueThenQueue_multipleFrames_notifiesListener() throws Exception {
    long contentTimeUs = 100_000L;
    long displayTimeNs = Clock.DEFAULT.nanoTime();
    AtomicReference<AsyncFrame> asyncFrameRef = new AtomicReference<>();
    CountDownLatch wakeupLatch = new CountDownLatch(1);
    ConditionVariable allowSurfaceHolderExecution = new ConditionVariable();
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    Future<?> unused =
        surfaceHolderExecutor.submit(() -> allowSurfaceHolderExecution.block(TEST_TIMEOUT_MS));

    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
    AsyncFrame asyncFrame =
        frameWriter.dequeueInputFrame(
            /* wakeupExecutor= */ directExecutor(),
            /* wakeupListener= */ () -> {
              asyncFrameRef.set(frameWriter.dequeueInputFrame(directExecutor(), () -> {}));
              wakeupLatch.countDown();
            });

    assertThat(asyncFrame).isNull();

    allowSurfaceHolderExecution.open();

    assertThat(wakeupLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
    Frame frame = asyncFrameRef.get().frame;
    Frame outputFrame = createOutputFrame(frame, displayTimeNs, contentTimeUs);

    frameWriter.queueInputFrame(outputFrame, /* writeCompleteFence= */ null);

    assertThat(listener.renderedLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
    assertThat(listener.lastPresentationTimeUs).isEqualTo(contentTimeUs);
    assertThat(listener.lastReleaseTimeNs).isEqualTo(displayTimeNs);
    assertThat(listener.lastFormat).isEqualTo(format);

    surfaceHolder.drainSurface();

    // All subsequent frames should be dequeued synchronously.
    for (int i = 0; i < 10; i++) {
      contentTimeUs *= 2;
      displayTimeNs = Clock.DEFAULT.nanoTime();
      asyncFrame =
          frameWriter.dequeueInputFrame(
              /* wakeupExecutor= */ directExecutor(),
              /* wakeupListener= */ () -> {
                throw new AssertionError("Unexpected wakeup listener");
              });

      assertThat(asyncFrame).isNotNull();
      frame = asyncFrame.frame;
      outputFrame = createOutputFrame(frame, displayTimeNs, contentTimeUs);
      frameWriter.queueInputFrame(outputFrame, /* writeCompleteFence= */ null);

      assertThat(listener.renderedLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
      assertThat(listener.lastPresentationTimeUs).isEqualTo(contentTimeUs);
      assertThat(listener.lastReleaseTimeNs).isEqualTo(displayTimeNs);
      assertThat(listener.lastFormat).isEqualTo(format);

      surfaceHolder.drainSurface();
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 29) // TODO(b/507446982): Enable on all APIs when issue is fixed.
  public void dequeueThenConfigure_returnsNewFormatOnNextDequeue() throws Exception {
    AtomicReference<AsyncFrame> asyncFrameRef = new AtomicReference<>();
    AtomicReference<CountDownLatch> wakeupLatchRef = new AtomicReference<>(new CountDownLatch(1));
    ConditionVariable allowSurfaceHolderExecution = new ConditionVariable();
    Format format1 =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    Format format2 =
        new Format.Builder()
            .setWidth(WIDTH * 2)
            .setHeight(HEIGHT * 2)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    Future<?> unused =
        surfaceHolderExecutor.submit(() -> allowSurfaceHolderExecution.block(TEST_TIMEOUT_MS));

    frameWriter.configure(format1, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
    AsyncFrame asyncFrame1 =
        frameWriter.dequeueInputFrame(
            /* wakeupExecutor= */ directExecutor(),
            /* wakeupListener= */ () -> {
              asyncFrameRef.set(frameWriter.dequeueInputFrame(directExecutor(), () -> {}));
              wakeupLatchRef.get().countDown();
            });

    assertThat(asyncFrame1).isNull();

    allowSurfaceHolderExecution.open();

    assertThat(wakeupLatchRef.get().await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
    Frame frame1 = asyncFrameRef.get().frame;
    assertThat(frame1.getFormat()).isEqualTo(format1);

    frameWriter.queueInputFrame(frame1, /* writeCompleteFence= */ null);

    assertThat(listener.renderedLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
    assertThat(listener.lastFormat).isEqualTo(format1);

    surfaceHolder.drainSurface();

    // Reset the latches for the next frame.
    allowSurfaceHolderExecution.close();
    Future<?> unused2 =
        surfaceHolderExecutor.submit(() -> allowSurfaceHolderExecution.block(TEST_TIMEOUT_MS));
    wakeupLatchRef.set(new CountDownLatch(1));
    listener.renderedLatch = new CountDownLatch(1);
    CountDownLatch callbackLatch = new CountDownLatch(1);
    callbackHandler.post(callbackLatch::countDown);
    assertThat(callbackLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();

    frameWriter.configure(format2, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
    AsyncFrame asyncFrame2 =
        frameWriter.dequeueInputFrame(
            /* wakeupExecutor= */ directExecutor(),
            /* wakeupListener= */ () -> {
              asyncFrameRef.set(frameWriter.dequeueInputFrame(directExecutor(), () -> {}));
              wakeupLatchRef.get().countDown();
            });

    assertThat(asyncFrame2).isNull();

    allowSurfaceHolderExecution.open();

    assertThat(wakeupLatchRef.get().await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
    Frame frame2 = asyncFrameRef.get().frame;
    assertThat(frame2.getFormat()).isEqualTo(format2);

    frameWriter.queueInputFrame(frame2, /* writeCompleteFence= */ null);

    assertThat(listener.renderedLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
    assertThat(listener.lastFormat).isEqualTo(format2);
  }

  @Test
  @SdkSuppress(minSdkVersion = 29, maxSdkVersion = 32)
  public void queueInputFrame_whenNativeCopyFails_reportsError() throws Exception {
    AtomicReference<AsyncFrame> asyncFrameRef = new AtomicReference<>();
    CountDownLatch wakeupLatch = new CountDownLatch(1);
    ConditionVariable allowSurfaceHolderExecution = new ConditionVariable();
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    nativeHelpers.shouldSucceed = false;
    Future<?> unused =
        surfaceHolderExecutor.submit(() -> allowSurfaceHolderExecution.block(TEST_TIMEOUT_MS));

    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
    AsyncFrame asyncFrame =
        frameWriter.dequeueInputFrame(
            directExecutor(),
            () -> {
              asyncFrameRef.set(frameWriter.dequeueInputFrame(directExecutor(), () -> {}));
              wakeupLatch.countDown();
            });

    assertThat(asyncFrame).isNull();
    allowSurfaceHolderExecution.open();
    assertThat(wakeupLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();

    HardwareBufferFrame frame = (HardwareBufferFrame) asyncFrameRef.get().frame;
    frameWriter.queueInputFrame(frame, /* writeCompleteFence= */ null);

    assertThat(listener.errorLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
    assertThat(listener.lastException).isNotNull();
    assertThat(listener.lastException)
        .hasMessageThat()
        .contains("Failed to copy HardwareBuffer via JNI.");
    listener.lastException = null;
  }

  @Test
  @SdkSuppress(minSdkVersion = 28)
  public void configure_onApi28AndAbove_propagatesPixelFormat() throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setPixelFormat(HardwareBuffer.RGB_565)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();

    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
    AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);

    HardwareBufferFrame frame = (HardwareBufferFrame) asyncFrame.frame;
    assertThat(frame.getFormat()).isEqualTo(format);
    assertThat(frame.getHardwareBuffer().getFormat()).isEqualTo(HardwareBuffer.RGB_565);
  }

  @Test
  @SdkSuppress(maxSdkVersion = 27)
  public void configure_belowApi28_propagatesPixelFormat() throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setPixelFormat(ImageFormat.YV12)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();

    frameWriter.configure(format, /* usage= */ 0);
    AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);

    ImagePlanesFrame frame = (ImagePlanesFrame) asyncFrame.frame;
    assertThat(frame.getFormat()).isEqualTo(format);
    assertThat(checkNotNull(surfaceHolder.imageReader).getImageFormat())
        .isEqualTo(ImageFormat.YV12);
  }

  @Test
  @SdkSuppress(minSdkVersion = 28)
  public void
      configure_withSdrFormatWithoutPixelFormatOnApi28AndAbove_propagatesDefaultSdrPixelFormat()
          throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);

    AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);

    assertThat(asyncFrame.frame.getFormat().pixelFormat).isEqualTo(Format.NO_VALUE);
    assertThat(asyncFrame.frame).isInstanceOf(HardwareBufferFrame.class);
    HardwareBufferFrame frame = (HardwareBufferFrame) asyncFrame.frame;
    assertThat(frame.getHardwareBuffer().getFormat()).isEqualTo(HardwareBuffer.RGBA_8888);
  }

  @Test
  @SdkSuppress(maxSdkVersion = 27)
  public void configure_withSdrFormatWithoutPixelFormatBelowApi28_propagatesDefaultSdrPixelFormat()
      throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);

    AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);

    assertThat(asyncFrame.frame.getFormat().pixelFormat).isEqualTo(ImageFormat.YV12);
    assertThat(asyncFrame.frame).isInstanceOf(ImagePlanesFrame.class);
    assertThat(checkNotNull(surfaceHolder.imageReader).getImageFormat())
        .isEqualTo(ImageFormat.YV12);
  }

  @Test
  @SdkSuppress(minSdkVersion = 34)
  public void configure_withHdrFormatWithoutPixelFormat_propagatesDefaultHdrPixelFormat()
      throws Exception {
    AtomicReference<AsyncFrame> asyncFrameRef = new AtomicReference<>();
    CountDownLatch wakeupLatch = new CountDownLatch(1);
    ConditionVariable allowSurfaceHolderExecution = new ConditionVariable();
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(
                new ColorInfo.Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorRange(C.COLOR_RANGE_LIMITED)
                    .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                    .build())
            .build();
    Future<?> unused =
        surfaceHolderExecutor.submit(() -> allowSurfaceHolderExecution.block(TEST_TIMEOUT_MS));

    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
    AsyncFrame asyncFrame =
        frameWriter.dequeueInputFrame(
            /* wakeupExecutor= */ directExecutor(),
            /* wakeupListener= */ () -> {
              asyncFrameRef.set(frameWriter.dequeueInputFrame(directExecutor(), () -> {}));
              wakeupLatch.countDown();
            });

    assertThat(asyncFrame).isNull();

    allowSurfaceHolderExecution.open();

    assertThat(wakeupLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
    asyncFrame = asyncFrameRef.get();
    assertThat(asyncFrame).isNotNull();
    HardwareBufferFrame frame = (HardwareBufferFrame) asyncFrame.frame;
    assertThat(frame.getFormat().pixelFormat).isEqualTo(Format.NO_VALUE);
    assertThat(frame.getHardwareBuffer().getFormat()).isEqualTo(HardwareBuffer.RGBA_1010102);
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  public void surfaceChanged_afterQueueInputFrame_rendersLastFrame() throws Exception {
    queueFrameAndDestroySurface();
    CountDownLatch imageLatch = new CountDownLatch(1);
    surfaceHolder.imageReader.setOnImageAvailableListener(
        reader -> imageLatch.countDown(), callbackHandler);

    frameWriter.surfaceChanged(surfaceHolder, PixelFormat.RGBA_8888, WIDTH, HEIGHT);

    assertThat(imageLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
    try (Image image = surfaceHolder.imageReader.acquireNextImage()) {
      assertThat(image).isNotNull();
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  public void surfaceChanged_afterQueueInputFrame_closesRestoredFrameHardwareBuffer()
      throws Exception {
    queueFrameAndDestroySurface();

    frameWriter.surfaceChanged(surfaceHolder, PixelFormat.RGBA_8888, WIDTH, HEIGHT);

    HardwareBuffer restoredFrameHardwareBuffer = nativeHelpers.lastCopyDestination;
    assertThat(restoredFrameHardwareBuffer).isNotNull();
    assertThat(restoredFrameHardwareBuffer.isClosed()).isTrue();
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  public void surfaceChanged_nativeCopyFails_closesRestoredHardwareBuffer() throws Exception {
    queueFrameAndDestroySurface();
    nativeHelpers.shouldSucceed = false;

    frameWriter.surfaceChanged(surfaceHolder, PixelFormat.RGBA_8888, WIDTH, HEIGHT);
    waitHandlerIdle(callbackHandler);

    HardwareBuffer restoredFrameHardwareBuffer = nativeHelpers.lastCopyDestination;
    assertThat(restoredFrameHardwareBuffer).isNotNull();
    assertThat(restoredFrameHardwareBuffer.isClosed()).isTrue();
    try (Image image = surfaceHolder.imageReader.acquireNextImage()) {
      // Dequeue two frames to verify the unqueued backup Image was closed and full ImageWriter
      // capacity (2) remains available.
      AsyncFrame nextFrame1 = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
      AsyncFrame nextFrame2 = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
      assertThat(image).isNull();
      assertThat(nextFrame1).isNotNull();
      assertThat(nextFrame2).isNotNull();
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  public void surfaceChanged_nonRgbaFormatAfterSurfaceDestroyed_doesNotRestoreBackupFrame()
      throws Exception {
    queueFrameAndDestroySurface(HardwareBuffer.RGB_565);

    frameWriter.surfaceChanged(surfaceHolder, PixelFormat.RGB_565, WIDTH, HEIGHT);

    assertThat(nativeHelpers.lastCopyDestination).isNull();
    try (Image image = surfaceHolder.imageReader.acquireNextImage()) {
      assertThat(image).isNull();
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 34)
  public void surfaceChanged_rgbaFp16WithoutNativeHelpersOnApi34_doesNotRestoreBackupFrame()
      throws Exception {
    frameWriter.close();
    frameWriter =
        SurfaceHolderFrameWriter.create(
            surfaceHolder, surfaceHolderExecutor, listener, directExecutor());
    queueFrameAndDestroySurface(HardwareBuffer.RGBA_FP16);

    frameWriter.surfaceChanged(surfaceHolder, PixelFormat.RGBA_F16, WIDTH, HEIGHT);

    assertThat(listener.lastException).isNull();
    try (Image image = surfaceHolder.imageReader.acquireNextImage()) {
      assertThat(image).isNull();
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  public void surfaceChanged_rgba8888WithoutNativeHelpersOnApi33_restoresBackupFrame()
      throws Exception {
    frameWriter.close();
    frameWriter =
        SurfaceHolderFrameWriter.create(
            surfaceHolder, surfaceHolderExecutor, listener, directExecutor());
    queueFrameAndDestroySurface(HardwareBuffer.RGBA_8888);
    CountDownLatch imageLatch = new CountDownLatch(1);
    surfaceHolder.imageReader.setOnImageAvailableListener(
        reader -> imageLatch.countDown(), callbackHandler);

    frameWriter.surfaceChanged(surfaceHolder, PixelFormat.RGBA_8888, WIDTH, HEIGHT);

    assertThat(listener.lastException).isNull();
    assertThat(imageLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
    try (Image image = surfaceHolder.imageReader.acquireNextImage()) {
      assertThat(image).isNotNull();
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  public void queueInputFrame_withFenceAfterSurfaceDestroyed_dropsFrameAndClosesFence()
      throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
    AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);
    SyncFenceWrapper writeCompleteFence = createSyncFence();
    frameWriter.surfaceDestroyed(surfaceHolder);

    frameWriter.queueInputFrame(asyncFrame.frame, writeCompleteFence);

    // frameWriter closes writeCompleteFence when dropping the stale frame (without duplicating it).
    assertThrows(IllegalStateException.class, writeCompleteFence::asSyncFence);
    // The dropped frame is never rendered, so the latch isn't counted down.
    assertThat(listener.renderedLatch.getCount()).isEqualTo(1);
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  public void queueInputFrame_withFence_closesFence() throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
    AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);
    SyncFenceWrapper writeCompleteFence = createSyncFence();

    frameWriter.queueInputFrame(asyncFrame.frame, writeCompleteFence);

    // frameWriter duplicates the fence as a native fd and closes writeCompleteFence.
    assertThrows(IllegalStateException.class, writeCompleteFence::asSyncFence);
  }

  @Test
  @SdkSuppress(minSdkVersion = 28, maxSdkVersion = 32)
  public void queueInputFrame_fenceBelowApi33_awaitsAndClosesBeforeCopy() throws Exception {
    EGLDisplay eglDisplay = GlUtil.getDefaultEglDisplay();
    String extensions = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS);
    assumeTrue(extensions != null && extensions.contains("EGL_KHR_fence_sync"));
    frameWriter.close();
    List<String> events = new ArrayList<>();
    HardwareBufferNativeHelpers trackingNativeHelpers =
        new HardwareBufferNativeHelpers() {
          @RequiresApi(26)
          @Override
          public boolean nativeCopyBitmapToHardwareBuffer(Bitmap bitmap, HardwareBuffer hb) {
            return HardwareBufferJni.INSTANCE.nativeCopyBitmapToHardwareBuffer(bitmap, hb);
          }

          @RequiresApi(26)
          @Override
          public boolean nativeCopyHardwareBufferToHardwareBuffer(
              HardwareBuffer srcHb, HardwareBuffer dstHb) {
            events.add("copy");
            return HardwareBufferJni.INSTANCE.nativeCopyHardwareBufferToHardwareBuffer(
                srcHb, dstHb);
          }

          @Override
          public long nativeCreateEglSyncFence(long displayHandle) {
            return HardwareBufferJni.INSTANCE.nativeCreateEglSyncFence(displayHandle);
          }

          @Override
          public boolean nativeClientWaitEglSync(
              long displayHandle, long eglSyncHandle, long timeoutNs) {
            boolean waited =
                HardwareBufferJni.INSTANCE.nativeClientWaitEglSync(
                    displayHandle, eglSyncHandle, timeoutNs);
            events.add(waited ? "wait" : "waitFailed");
            return waited;
          }

          @Override
          public boolean nativeWaitEglSync(long displayHandle, long eglSyncHandle) {
            return HardwareBufferJni.INSTANCE.nativeWaitEglSync(displayHandle, eglSyncHandle);
          }

          @Override
          public void nativeDestroyEglSync(long displayHandle, long eglSyncHandle) {
            events.add("destroy");
            HardwareBufferJni.INSTANCE.nativeDestroyEglSync(displayHandle, eglSyncHandle);
          }
        };
    EGLContext eglContext = GlUtil.createEglContext(eglDisplay);
    EGLSurface placeholderSurface =
        GlUtil.createFocusedPlaceholderEglSurface(eglContext, eglDisplay);
    @Nullable SyncFenceWrapper writeCompleteFence = null;
    try {
      frameWriter =
          SurfaceHolderFrameWriter.create(
              surfaceHolder,
              surfaceHolderExecutor,
              listener,
              directExecutor(),
              trackingNativeHelpers);
      Format format =
          new Format.Builder()
              .setWidth(WIDTH)
              .setHeight(HEIGHT)
              .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
              .build();
      frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
      AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);
      ImmutableList<SyncFenceWrapper> syncFences =
          GlUtil.createSyncFences(/* count= */ 1, trackingNativeHelpers);
      assertThat(syncFences).hasSize(1);
      writeCompleteFence = syncFences.get(0);

      frameWriter.queueInputFrame(asyncFrame.frame, writeCompleteFence);

      assertThat(events).containsExactly("wait", "destroy", "copy").inOrder();
    } finally {
      if (writeCompleteFence != null) {
        writeCompleteFence.close();
      }
      GlUtil.destroyEglSurface(eglDisplay, placeholderSurface);
      GlUtil.destroyEglContext(eglDisplay, eglContext);
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 28, maxSdkVersion = 32)
  public void queueInputFrame_fenceBelowApi33WaitFails_dropsFrameWithoutCopy() throws Exception {
    EGLDisplay eglDisplay = GlUtil.getDefaultEglDisplay();
    String extensions = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS);
    assumeTrue(extensions != null && extensions.contains("EGL_KHR_fence_sync"));
    frameWriter.close();
    List<String> events = new ArrayList<>();
    HardwareBufferNativeHelpers trackingNativeHelpers =
        new HardwareBufferNativeHelpers() {
          @RequiresApi(26)
          @Override
          public boolean nativeCopyBitmapToHardwareBuffer(Bitmap bitmap, HardwareBuffer hb) {
            return HardwareBufferJni.INSTANCE.nativeCopyBitmapToHardwareBuffer(bitmap, hb);
          }

          @RequiresApi(26)
          @Override
          public boolean nativeCopyHardwareBufferToHardwareBuffer(
              HardwareBuffer srcHb, HardwareBuffer dstHb) {
            events.add("copy");
            return HardwareBufferJni.INSTANCE.nativeCopyHardwareBufferToHardwareBuffer(
                srcHb, dstHb);
          }

          @Override
          public long nativeCreateEglSyncFence(long displayHandle) {
            return HardwareBufferJni.INSTANCE.nativeCreateEglSyncFence(displayHandle);
          }

          @Override
          public boolean nativeClientWaitEglSync(
              long displayHandle, long eglSyncHandle, long timeoutNs) {
            boolean unused =
                HardwareBufferJni.INSTANCE.nativeClientWaitEglSync(
                    displayHandle, eglSyncHandle, timeoutNs);
            events.add("wait");
            return false;
          }

          @Override
          public boolean nativeWaitEglSync(long displayHandle, long eglSyncHandle) {
            return HardwareBufferJni.INSTANCE.nativeWaitEglSync(displayHandle, eglSyncHandle);
          }

          @Override
          public void nativeDestroyEglSync(long displayHandle, long eglSyncHandle) {
            events.add("destroy");
            HardwareBufferJni.INSTANCE.nativeDestroyEglSync(displayHandle, eglSyncHandle);
          }
        };
    EGLContext eglContext = GlUtil.createEglContext(eglDisplay);
    EGLSurface placeholderSurface =
        GlUtil.createFocusedPlaceholderEglSurface(eglContext, eglDisplay);
    @Nullable SyncFenceWrapper writeCompleteFence = null;
    try {
      frameWriter =
          SurfaceHolderFrameWriter.create(
              surfaceHolder,
              surfaceHolderExecutor,
              listener,
              directExecutor(),
              trackingNativeHelpers);
      Format format =
          new Format.Builder()
              .setWidth(WIDTH)
              .setHeight(HEIGHT)
              .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
              .build();
      frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
      AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);
      ImmutableList<SyncFenceWrapper> syncFences =
          GlUtil.createSyncFences(/* count= */ 1, trackingNativeHelpers);
      assertThat(syncFences).hasSize(1);
      writeCompleteFence = syncFences.get(0);

      frameWriter.queueInputFrame(asyncFrame.frame, writeCompleteFence);

      assertThat(events).containsExactly("wait", "destroy").inOrder();
      assertThat(listener.renderedLatch.getCount()).isEqualTo(1);
      assertThat(listener.lastException).isNull();
    } finally {
      if (writeCompleteFence != null) {
        writeCompleteFence.close();
      }
      GlUtil.destroyEglSurface(eglDisplay, placeholderSurface);
      GlUtil.destroyEglContext(eglDisplay, eglContext);
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  // SurfaceHolder.Callback.surfaceChanged is @PixelFormat.Format-annotated even for YUV formats.
  @SuppressWarnings("WrongConstant")
  public void surfaceChanged_withYuvFormat_skipsRestoreWithoutQueueingImage() throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setPixelFormat(HardwareBuffer.YCBCR_420_888)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_CPU_WRITE_OFTEN);
    AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);
    frameWriter.queueInputFrame(asyncFrame.frame, /* writeCompleteFence= */ null);
    waitHandlerIdle(callbackHandler);
    waitExecutorIdle(surfaceHolderExecutor);
    surfaceHolder.drainSurface();
    frameWriter.surfaceDestroyed(surfaceHolder);

    frameWriter.surfaceChanged(surfaceHolder, ImageFormat.YUV_420_888, WIDTH, HEIGHT);
    waitHandlerIdle(callbackHandler);

    try (Image acquiredImage = surfaceHolder.imageReader.acquireNextImage()) {
      assertThat(acquiredImage).isNull();
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 29) // TODO(b/507446982): Enable on all APIs when issue is fixed.
  public void dequeueInputFrame_releaseWithoutQueueing_restoresCapacity() throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
    List<AsyncFrame> dequeuedFrames = new ArrayList<>();

    // Dequeue and release more frames than CAPACITY (2) without calling queueInputFrame.
    for (int i = 0; i < 4; i++) {
      AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);
      dequeuedFrames.add(asyncFrame);
      ((ReferenceCounter) asyncFrame.frame).release(/* releaseFence= */ null);
    }

    assertThat(dequeuedFrames).hasSize(4);
    assertThat(dequeuedFrames).doesNotContain(null);
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  public void dequeueInputFrame_directWriterAtCapacity_wakesOnRelease() throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_CPU_WRITE_OFTEN);
    CountDownLatch wakeupLatch = new CountDownLatch(1);
    AsyncFrame frame1 = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    AsyncFrame unusedFrame2 = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));

    AsyncFrame frameAtCapacity =
        trackForRelease(frameWriter.dequeueInputFrame(directExecutor(), wakeupLatch::countDown));
    ((ReferenceCounter) frame1.frame).release(/* releaseFence= */ null);
    boolean wakeupTriggered = wakeupLatch.await(TEST_TIMEOUT_MS, MILLISECONDS);
    AsyncFrame frameAfterRelease =
        trackForRelease(frameWriter.dequeueInputFrame(directExecutor(), () -> {}));

    assertThat(frameAtCapacity).isNull();
    assertThat(wakeupTriggered).isTrue();
    assertThat(frameAfterRelease).isNotNull();
  }

  @Test
  @SdkSuppress(minSdkVersion = 29) // TODO(b/507446982): Enable on all APIs when issue is fixed.
  public void queueInputFrame_thenReleaseFrameAgain_doesNotDoubleRecycleOrThrow() throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
    List<AsyncFrame> dequeuedFrames = new ArrayList<>();

    for (int i = 0; i < 4; i++) {
      AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);
      dequeuedFrames.add(asyncFrame);
      frameWriter.queueInputFrame(asyncFrame.frame, /* writeCompleteFence= */ null);
      // Releasing the frame handle after queueInputFrame has already consumed it should be a no-op.
      ((ReferenceCounter) asyncFrame.frame).release(/* releaseFence= */ null);
      surfaceHolder.drainSurface();
    }

    assertThat(dequeuedFrames).hasSize(4);
    assertThat(dequeuedFrames).doesNotContain(null);
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  public void dequeueThenQueue_withP010FormatOnApi33_notifiesListener() throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setPixelFormat(HardwareBuffer.YCBCR_P010)
            .setColorInfo(
                new ColorInfo.Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorRange(C.COLOR_RANGE_LIMITED)
                    .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                    .build())
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_CPU_WRITE_OFTEN);

    AsyncFrame asyncFrame = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    HardwareBufferFrame frame = (HardwareBufferFrame) asyncFrame.frame;
    int hardwareBufferFormat = frame.getHardwareBuffer().getFormat();
    frameWriter.queueInputFrame(frame, /* writeCompleteFence= */ null);

    assertThat(hardwareBufferFormat).isEqualTo(HardwareBuffer.YCBCR_P010);
    assertThat(listener.renderedLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
    assertThat(listener.lastFormat).isEqualTo(format);
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  public void release_afterSurfaceDestroyed_doesNotCorruptRecreatedCapacity() throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_CPU_WRITE_OFTEN);
    AsyncFrame staleFrame = dequeueInputFrameWithTimeout(frameWriter);
    frameWriter.surfaceDestroyed(surfaceHolder);
    frameWriter.surfaceChanged(surfaceHolder, PixelFormat.RGBA_8888, WIDTH, HEIGHT);
    waitHandlerIdle(callbackHandler);

    ((ReferenceCounter) staleFrame.frame).release(/* releaseFence= */ null);

    AsyncFrame newFrame1 = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    AsyncFrame newFrame2 = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    AsyncFrame extraFrame =
        trackForRelease(frameWriter.dequeueInputFrame(directExecutor(), () -> {}));
    assertThat(newFrame1).isNotNull();
    assertThat(newFrame2).isNotNull();
    assertThat(extraFrame).isNull();
  }

  @Test
  @SdkSuppress(minSdkVersion = 29, maxSdkVersion = 32)
  public void queueInputFrame_needsCopyAtCapacity_wakesUp() throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
    CountDownLatch wakeupLatch = new CountDownLatch(1);
    AsyncFrame frame1 = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    AsyncFrame frameAtCapacity =
        trackForRelease(frameWriter.dequeueInputFrame(directExecutor(), wakeupLatch::countDown));

    frameWriter.queueInputFrame(frame1.frame, /* writeCompleteFence= */ null);
    boolean wakeupTriggered = wakeupLatch.await(TEST_TIMEOUT_MS, MILLISECONDS);
    AsyncFrame frameAfterQueue =
        trackForRelease(frameWriter.dequeueInputFrame(directExecutor(), () -> {}));

    assertThat(frameAtCapacity).isNull();
    assertThat(wakeupTriggered).isTrue();
    assertThat(frameAfterQueue).isNotNull();
  }

  @Test
  @SdkSuppress(maxSdkVersion = 27)
  public void dequeueInputFrame_belowApi28Release_restoresCapacity() throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ 0);
    List<AsyncFrame> dequeuedFrames = new ArrayList<>();

    for (int i = 0; i < 4; i++) {
      AsyncFrame asyncFrame = dequeueInputFrameWithTimeout(frameWriter);
      dequeuedFrames.add(asyncFrame);
      ((ReferenceCounter) asyncFrame.frame).release(/* releaseFence= */ null);
    }

    assertThat(dequeuedFrames).hasSize(4);
    assertThat(dequeuedFrames).doesNotContain(null);
  }

  @Test
  @SdkSuppress(minSdkVersion = 29, maxSdkVersion = 32)
  public void queueInputFrame_retainedNeedsCopyHandle_wakesOnFinalRelease() throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
    CountDownLatch wakeupLatch = new CountDownLatch(1);
    AsyncFrame frame1 = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    DefaultHardwareBufferFrame retainedHandle =
        ((DefaultHardwareBufferFrame) frame1.frame)
            .buildUpon()
            .shouldIncrementReferenceCount()
            .build();
    framesToRelease.add(retainedHandle);
    AsyncFrame unusedFrame2 = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));

    frameWriter.queueInputFrame(frame1.frame, /* writeCompleteFence= */ null);
    // HardwareBufferPool has CAPACITY=2 and retainedHandle keeps frame1's buffer checked out,
    // while frame2 holds the second pooled buffer, so the next dequeue returns null.
    AsyncFrame frameAtCapacity =
        trackForRelease(frameWriter.dequeueInputFrame(directExecutor(), wakeupLatch::countDown));
    boolean wakeupBeforeRelease = wakeupLatch.getCount() == 0;
    retainedHandle.release(/* releaseFence= */ null);
    boolean wakeupAfterRelease = wakeupLatch.await(TEST_TIMEOUT_MS, MILLISECONDS);

    assertThat(frameAtCapacity).isNull();
    assertThat(wakeupBeforeRelease).isFalse();
    assertThat(wakeupAfterRelease).isTrue();
  }

  @Test
  @SdkSuppress(minSdkVersion = 29, maxSdkVersion = 32)
  public void close_withOutstandingNeedsCopyFrame_releaseDoesNotThrowOrWakeUp() throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
    CountDownLatch wakeupLatch = new CountDownLatch(1);
    AsyncFrame frame1 = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    AsyncFrame unusedFrame2 = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    AsyncFrame frameAtCapacity =
        trackForRelease(frameWriter.dequeueInputFrame(directExecutor(), wakeupLatch::countDown));

    frameWriter.close();
    ((ReferenceCounter) frame1.frame).release(/* releaseFence= */ null);

    assertThat(frameAtCapacity).isNull();
    assertThat(wakeupLatch.getCount()).isEqualTo(1);
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  public void release_afterConfigure_doesNotCorruptRecreatedCapacity() throws Exception {
    Format initialFormat =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    Format newFormat =
        new Format.Builder()
            .setWidth(WIDTH / 2)
            .setHeight(HEIGHT / 2)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(initialFormat, /* usage= */ 0);
    waitExecutorIdle(surfaceHolderExecutor);
    waitHandlerIdle(callbackHandler);
    waitHandlerIdle(callbackHandler);
    AsyncFrame staleFrame = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    frameWriter.configure(newFormat, /* usage= */ 0);
    waitExecutorIdle(surfaceHolderExecutor);
    waitHandlerIdle(callbackHandler);
    waitHandlerIdle(callbackHandler);
    AsyncFrame unusedNewFrame1 = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));

    ((ReferenceCounter) staleFrame.frame).release(/* releaseFence= */ null);
    AsyncFrame newFrame2 = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    AsyncFrame extraFrame =
        trackForRelease(frameWriter.dequeueInputFrame(directExecutor(), () -> {}));

    assertThat(newFrame2).isNotNull();
    assertThat(extraFrame).isNull();
  }

  @Test
  @SdkSuppress(minSdkVersion = 29, maxSdkVersion = 32)
  public void dequeueInputFrame_releaseNeedsCopyWithFence_recyclesBuffer() throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ Frame.USAGE_GPU_SAMPLED_IMAGE);
    AsyncFrame frame1 = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    SyncFenceWrapper releaseFence = createSyncFence();

    ((ReferenceCounter) frame1.frame).release(releaseFence);
    AsyncFrame frameAfterRelease = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    try {
      // TODO(b/540859379): Assert acquireFence is non-null once FrameSharedState forwards fences.
      assertThat(frameAfterRelease.acquireFence).isNull();
    } finally {
      if (frameAfterRelease.acquireFence != null) {
        frameAfterRelease.acquireFence.close();
      }
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  public void close_withOutstandingDirectFrame_releaseDoesNotThrowOrWakeUp() throws Exception {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    frameWriter.configure(format, /* usage= */ 0);
    CountDownLatch wakeupLatch = new CountDownLatch(1);
    AsyncFrame frame1 = trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    trackForRelease(dequeueInputFrameWithTimeout(frameWriter));
    AsyncFrame frameAtCapacity =
        frameWriter.dequeueInputFrame(directExecutor(), wakeupLatch::countDown);
    assertThat(frameAtCapacity).isNull();

    frameWriter.close();
    ((ReferenceCounter) frame1.frame).release(/* releaseFence= */ null);

    assertThat(wakeupLatch.getCount()).isEqualTo(1);
  }

  @SuppressWarnings("PatternMatchingInstanceof") // TODO(b/561916275): Remove when issue is fixed.
  private static Frame createOutputFrame(Frame frame, long displayTimeNs, long contentTimeUs) {
    if (frame instanceof HardwareBufferFrame) {
      return ((HardwareBufferFrame) frame)
          .buildUpon()
          .setMetadata(ImmutableMap.of(Frame.KEY_DISPLAY_TIME_NS, displayTimeNs))
          .setContentTimeUs(contentTimeUs)
          .build();
    } else if (frame instanceof ImagePlanesFrame) {
      return ((ImagePlanesFrame) frame)
          .buildUpon()
          .setMetadata(ImmutableMap.of(Frame.KEY_DISPLAY_TIME_NS, displayTimeNs))
          .setContentTimeUs(contentTimeUs)
          .build();
    }
    throw new IllegalArgumentException("Unsupported frame type: " + frame.getClass());
  }

  /**
   * Queues a frame, drains it from the {@link #surfaceHolder} and destroys the surface, so that the
   * next surface change restores the last queued frame.
   */
  private void queueFrameAndDestroySurface() throws Exception {
    queueFrameAndDestroySurface(Format.NO_VALUE);
  }

  private void queueFrameAndDestroySurface(int pixelFormat) throws Exception {
    AtomicReference<AsyncFrame> asyncFrameRef = new AtomicReference<>();
    CountDownLatch wakeupLatch = new CountDownLatch(1);
    ConditionVariable allowSurfaceHolderExecution = new ConditionVariable();
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setPixelFormat(pixelFormat)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();
    Future<?> unused =
        surfaceHolderExecutor.submit(() -> allowSurfaceHolderExecution.block(TEST_TIMEOUT_MS));
    frameWriter.configure(format, /* usage= */ 0);
    AsyncFrame asyncFrame =
        frameWriter.dequeueInputFrame(
            /* wakeupExecutor= */ directExecutor(),
            /* wakeupListener= */ () -> {
              asyncFrameRef.set(frameWriter.dequeueInputFrame(directExecutor(), () -> {}));
              wakeupLatch.countDown();
            });
    checkState(asyncFrame == null);
    allowSurfaceHolderExecution.open();
    checkState(wakeupLatch.await(TEST_TIMEOUT_MS, MILLISECONDS));
    frameWriter.queueInputFrame(asyncFrameRef.get().frame, /* writeCompleteFence= */ null);
    waitHandlerIdle(callbackHandler);
    waitExecutorIdle(surfaceHolderExecutor);
    surfaceHolder.drainSurface();
    frameWriter.surfaceDestroyed(surfaceHolder);
  }

  @CanIgnoreReturnValue
  private @Nullable AsyncFrame trackForRelease(@Nullable AsyncFrame asyncFrame) {
    if (asyncFrame != null) {
      framesToRelease.add((ReferenceCounter) asyncFrame.frame);
    }
    return asyncFrame;
  }

  private AsyncFrame dequeueInputFrameWithTimeout(SurfaceHolderFrameWriter frameWriter)
      throws InterruptedException {
    AtomicReference<AsyncFrame> asyncFrameRef = new AtomicReference<>();
    CountDownLatch wakeupLatch = new CountDownLatch(1);
    AsyncFrame asyncFrame =
        frameWriter.dequeueInputFrame(
            /* wakeupExecutor= */ directExecutor(),
            /* wakeupListener= */ () -> {
              asyncFrameRef.set(frameWriter.dequeueInputFrame(directExecutor(), () -> {}));
              wakeupLatch.countDown();
            });
    if (asyncFrame != null) {
      return asyncFrame;
    }
    checkState(
        wakeupLatch.await(TEST_TIMEOUT_MS, MILLISECONDS), "Timed out waiting for input frame.");
    return checkNotNull(asyncFrameRef.get());
  }

  private void waitHandlerIdle(Handler handler) throws InterruptedException {
    CountDownLatch latch = new CountDownLatch(1);
    handler.post(latch::countDown);
    assertThat(latch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
  }

  private void waitExecutorIdle(ExecutorService executor) throws Exception {
    Future<?> future = executor.submit(() -> {});
    future.get(TEST_TIMEOUT_MS, MILLISECONDS);
  }

  /**
   * A {@link FakeHardwareBufferNativeHelpers} that records the destination of the last {@link
   * HardwareBuffer} copy.
   */
  private static final class CapturingHardwareBufferNativeHelpers
      extends FakeHardwareBufferNativeHelpers {
    private volatile @Nullable HardwareBuffer lastCopyDestination;

    @Override
    public boolean nativeCopyHardwareBufferToHardwareBuffer(
        HardwareBuffer srcHb, HardwareBuffer dstHb) {
      lastCopyDestination = dstHb;
      return super.nativeCopyHardwareBufferToHardwareBuffer(srcHb, dstHb);
    }
  }

  private static class FakeListener implements SurfaceHolderFrameWriter.Listener {
    final CountDownLatch errorLatch;
    CountDownLatch renderedLatch;
    private long lastPresentationTimeUs;
    private long lastReleaseTimeNs;
    private @Nullable Format lastFormat;
    private @Nullable VideoFrameProcessingException lastException;

    private FakeListener() {
      renderedLatch = new CountDownLatch(1);
      errorLatch = new CountDownLatch(1);
      lastPresentationTimeUs = C.TIME_UNSET;
      lastReleaseTimeNs = C.TIME_UNSET;
    }

    @Override
    public void onFrameAboutToBeRendered(
        long presentationTimeUs, long releaseTimeNs, Format format) {
      lastPresentationTimeUs = presentationTimeUs;
      lastReleaseTimeNs = releaseTimeNs;
      lastFormat = format;
      renderedLatch.countDown();
    }

    @Override
    public void onError(VideoFrameProcessingException videoFrameProcessingException) {
      lastException = videoFrameProcessingException;
      errorLatch.countDown();
    }

    @Override
    public void onEnded() {}
  }
}
