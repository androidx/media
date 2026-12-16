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

import static androidx.media3.common.util.Util.isRunningOnEmulator;
import static androidx.media3.test.utils.BitmapPixelTestUtil.MAXIMUM_AVERAGE_PIXEL_ABSOLUTE_DIFFERENCE;
import static androidx.media3.test.utils.BitmapPixelTestUtil.getBitmapAveragePixelAbsoluteDifferenceArgb8888;
import static androidx.media3.test.utils.BitmapPixelTestUtil.readBitmap;
import static com.google.common.collect.Iterables.getOnlyElement;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static org.junit.Assume.assumeTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.HardwareBuffer;
import android.media.metrics.LogSessionId;
import android.opengl.EGL14;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import androidx.annotation.RequiresApi;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.ConditionVariable;
import androidx.media3.common.util.GlUtil;
import androidx.media3.common.video.AsyncFrame;
import androidx.media3.common.video.Frame;
import androidx.media3.common.video.HardwareBufferFrame;
import androidx.media3.common.video.HardwareBufferNativeHelpers;
import androidx.media3.common.video.ImagePlanesFrame;
import androidx.media3.common.video.ImagePlanesFrame.Plane;
import androidx.media3.common.video.SyncFenceWrapper;
import androidx.media3.effect.DefaultGlObjectsProvider;
import androidx.media3.effect.HardwareBufferJni;
import androidx.media3.transformer.AndroidTestUtil.ForceEncodeEncoderFactory;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import com.google.common.util.concurrent.MoreExecutors;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestName;
import org.junit.runner.RunWith;

/**
 * Android tests for {@link GlEncoderFrameWriter}. Tests hardware surfaces and real MediaCodec
 * instances, which are unsupported on Robolectric.
 */
@RunWith(AndroidJUnit4.class)
public final class GlEncoderFrameWriterAndroidTest {

  private static final long TEST_TIMEOUT_MS = isRunningOnEmulator() ? 20_000 : 10_000;
  private static final Format TEST_ENCODING_FORMAT =
      new Format.Builder()
          .setWidth(1280)
          .setHeight(720)
          .setSampleMimeType(MimeTypes.VIDEO_H264)
          .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
          .build();
  private static final int CAPACITY = 4;
  private static final int RGBA_BYTES_PER_PIXEL = 4;

  @Rule public final TestName testName = new TestName();

  private GlEncoderFrameWriter glEncoderFrameWriter;
  private AtomicReference<Codec> createdEncoder;
  private AtomicBoolean endOfStreamSignaled;
  private AtomicReference<VideoFrameProcessingException> errorException;
  private ConditionVariable eosCondition;
  private ConditionVariable errorCondition;

  @Before
  public void setUp() {
    Context context = ApplicationProvider.getApplicationContext();
    createdEncoder = new AtomicReference<>();
    endOfStreamSignaled = new AtomicBoolean();
    errorException = new AtomicReference<>();
    eosCondition = new ConditionVariable();
    errorCondition = new ConditionVariable();

    Codec.EncoderFactory encoderFactory =
        new ForwardingEncoderFactory(
            new ForceEncodeEncoderFactory(
                new DefaultEncoderFactory.Builder(context).setEnableFallback(false).build())) {
          @Override
          public Codec createForVideoEncoding(Format format, @Nullable LogSessionId logSessionId)
              throws ExportException {
            Codec encoder = super.createForVideoEncoding(format, logSessionId);
            createdEncoder.set(encoder);
            return encoder;
          }
        };

    glEncoderFrameWriter = createGlEncoderFrameWriter(encoderFactory);
  }

  @After
  public void tearDown() {
    if (glEncoderFrameWriter != null) {
      glEncoderFrameWriter.close();
    }
  }

  @Test
  public void configure_withImpossibleFormat_invokesErrorListener() throws Exception {
    Format impossibleFormat =
        new Format.Builder()
            .setWidth(1280)
            .setHeight(720)
            .setSampleMimeType("video/invalid")
            .build();

    glEncoderFrameWriter.configure(impossibleFormat, Frame.USAGE_VIDEO_ENCODE);

    if (errorException.get() == null) {
      errorCondition.block(TEST_TIMEOUT_MS);
    }

    assertThat(createdEncoder.get()).isNull();
    assertThat(errorException.get()).isNotNull();
  }

  @Test
  @SdkSuppress(minSdkVersion = 28)
  public void dequeueInputFrame_api28AndAbove_returnsHardwareBufferFrame() {
    glEncoderFrameWriter.configure(TEST_ENCODING_FORMAT, Frame.USAGE_VIDEO_ENCODE);

    AsyncFrame asyncFrame =
        glEncoderFrameWriter.dequeueInputFrame(/* wakeupExecutor= */ directExecutor(), () -> {});

    assertThat(errorException.get()).isNull();
    HardwareBufferFrame frame = (HardwareBufferFrame) asyncFrame.frame;
    assertThat(frame.getHardwareBuffer()).isNotNull();
    assertThat(frame.getFormat()).isEqualTo(createdEncoder.get().getConfigurationFormat());
  }

  @Test
  @SdkSuppress(maxSdkVersion = 27)
  public void
      dequeueInputFrame_belowApi28_returnsRgbaImagePlanesFrameMatchingFormatAndDimensions() {
    glEncoderFrameWriter.configure(TEST_ENCODING_FORMAT, Frame.USAGE_VIDEO_ENCODE);
    Format expectedFormat =
        createdEncoder
            .get()
            .getConfigurationFormat()
            .buildUpon()
            .setPixelFormat(PixelFormat.RGBA_8888)
            .build();

    AsyncFrame asyncFrame =
        glEncoderFrameWriter.dequeueInputFrame(/* wakeupExecutor= */ directExecutor(), () -> {});

    assertThat(errorException.get()).isNull();
    ImagePlanesFrame frame = (ImagePlanesFrame) asyncFrame.frame;
    assertThat(frame.getFormat()).isEqualTo(expectedFormat);
    Plane plane = getOnlyElement(frame.getPlanes());
    assertThat(plane.getPixelStride()).isEqualTo(RGBA_BYTES_PER_PIXEL);
    assertThat(plane.getRowStride()).isEqualTo(expectedFormat.width * RGBA_BYTES_PER_PIXEL);
    assertThat(plane.getBuffer().capacity())
        .isEqualTo(expectedFormat.width * expectedFormat.height * RGBA_BYTES_PER_PIXEL);
  }

  @Test
  public void dequeueInputFrame_atCapacity_returnsNullWithoutBlocking() {
    glEncoderFrameWriter.configure(TEST_ENCODING_FORMAT, Frame.USAGE_VIDEO_ENCODE);

    for (int i = 0; i < CAPACITY; i++) {
      AsyncFrame frame =
          glEncoderFrameWriter.dequeueInputFrame(/* wakeupExecutor= */ directExecutor(), () -> {});
      assertThat(frame).isNotNull();
    }

    // The capacity is exhausted. This should instantly return null instead of blocking.
    AsyncFrame nullFrame =
        glEncoderFrameWriter.dequeueInputFrame(/* wakeupExecutor= */ directExecutor(), () -> {});

    assertThat(nullFrame).isNull();
    assertThat(errorException.get()).isNull();
  }

  @Test
  public void queueInputFrame_withSdrColorInfo_completesWithoutError() throws Exception {
    Format srgbFormat =
        TEST_ENCODING_FORMAT.buildUpon().setColorInfo(ColorInfo.SDR_BT709_LIMITED).build();
    glEncoderFrameWriter.configure(srgbFormat, Frame.USAGE_VIDEO_ENCODE);

    AsyncFrame frame =
        glEncoderFrameWriter.dequeueInputFrame(/* wakeupExecutor= */ directExecutor(), () -> {});
    assertThat(frame).isNotNull();

    glEncoderFrameWriter.queueInputFrame(frame.frame, frame.acquireFence);
    glEncoderFrameWriter.signalEndOfStream();

    assertThat(eosCondition.block(TEST_TIMEOUT_MS)).isTrue();
    assertThat(errorException.get()).isNull();
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  public void queueInputFrame_withWriteCompleteFence_awaitsAndClosesFence() throws Exception {
    glEncoderFrameWriter.configure(TEST_ENCODING_FORMAT, Frame.USAGE_VIDEO_ENCODE);
    AsyncFrame frame =
        glEncoderFrameWriter.dequeueInputFrame(/* wakeupExecutor= */ directExecutor(), () -> {});
    SyncFenceWrapper writeCompleteFence = mock(SyncFenceWrapper.class);

    glEncoderFrameWriter.queueInputFrame(frame.frame, writeCompleteFence);
    glEncoderFrameWriter.signalEndOfStream();
    eosCondition.block(TEST_TIMEOUT_MS);

    verify(writeCompleteFence).awaitEglSyncOrCpuMs(anyLong());
    verify(writeCompleteFence).close();
  }

  @Test
  @SdkSuppress(minSdkVersion = 28)
  public void queueInputFrame_withEglSyncWriteCompleteFence_usesGpuWaitWithoutCpuWait()
      throws Exception {
    EGLDisplay eglDisplay = GlUtil.getDefaultEglDisplay();
    String extensions = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS);
    assumeTrue(extensions != null && extensions.contains("EGL_KHR_wait_sync"));
    List<String> events = new ArrayList<>();
    HardwareBufferNativeHelpers trackingHelpers =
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
            events.add("cpuWait");
            return HardwareBufferJni.INSTANCE.nativeClientWaitEglSync(
                displayHandle, eglSyncHandle, timeoutNs);
          }

          @Override
          public boolean nativeWaitEglSync(long displayHandle, long eglSyncHandle) {
            boolean waited =
                HardwareBufferJni.INSTANCE.nativeWaitEglSync(displayHandle, eglSyncHandle);
            events.add(waited ? "gpuWait" : "gpuWaitFailed");
            return waited;
          }

          @Override
          public void nativeDestroyEglSync(long displayHandle, long eglSyncHandle) {
            events.add("destroy");
            HardwareBufferJni.INSTANCE.nativeDestroyEglSync(displayHandle, eglSyncHandle);
          }
        };
    EGLContext producerContext = GlUtil.createEglContext(eglDisplay);
    EGLSurface producerSurface =
        GlUtil.createFocusedPlaceholderEglSurface(producerContext, eglDisplay);
    @Nullable SyncFenceWrapper writeCompleteFence = null;
    try {
      long displayHandle = eglDisplay.getNativeHandle();
      long eglSyncHandle = trackingHelpers.nativeCreateEglSyncFence(displayHandle);
      assertThat(eglSyncHandle).isNotEqualTo(0L);
      writeCompleteFence = SyncFenceWrapper.of(displayHandle, eglSyncHandle, trackingHelpers);
      GLES20.glFlush();
      GlUtil.checkGlError();

      glEncoderFrameWriter.configure(TEST_ENCODING_FORMAT, Frame.USAGE_VIDEO_ENCODE);
      AsyncFrame frame =
          glEncoderFrameWriter.dequeueInputFrame(/* wakeupExecutor= */ directExecutor(), () -> {});
      glEncoderFrameWriter.queueInputFrame(frame.frame, writeCompleteFence);
      glEncoderFrameWriter.signalEndOfStream();
      assertThat(eosCondition.block(TEST_TIMEOUT_MS)).isTrue();

      assertThat(events).containsExactly("gpuWait", "destroy").inOrder();
      assertThat(errorException.get()).isNull();
    } finally {
      glEncoderFrameWriter.close();
      if (writeCompleteFence != null) {
        writeCompleteFence.close();
      }
      GlUtil.destroyEglSurface(eglDisplay, producerSurface);
      GlUtil.destroyEglContext(eglDisplay, producerContext);
    }
  }

  @Test
  @SdkSuppress(maxSdkVersion = 27)
  public void queueInputFrame_belowApi28_rendersExpectedBitmap() throws Exception {
    glEncoderFrameWriter.close();
    SingleFrameCapturingEncoder.Factory capturingEncoderFactory =
        new SingleFrameCapturingEncoder.Factory();
    glEncoderFrameWriter = createGlEncoderFrameWriter(capturingEncoderFactory);
    Bitmap expectedBitmap = readBitmap("media/png/first_frame_1920x1080.png");
    Format format =
        TEST_ENCODING_FORMAT
            .buildUpon()
            .setWidth(expectedBitmap.getWidth())
            .setHeight(expectedBitmap.getHeight())
            .build();
    glEncoderFrameWriter.configure(format, Frame.USAGE_VIDEO_ENCODE);
    AsyncFrame asyncFrame =
        glEncoderFrameWriter.dequeueInputFrame(/* wakeupExecutor= */ directExecutor(), () -> {});
    ImagePlanesFrame frame = (ImagePlanesFrame) asyncFrame.frame;
    ByteBuffer buffer = getOnlyElement(frame.getPlanes()).getBuffer();
    expectedBitmap.copyPixelsToBuffer(buffer);
    buffer.rewind();

    glEncoderFrameWriter.queueInputFrame(frame, asyncFrame.acquireFence);
    glEncoderFrameWriter.signalEndOfStream();
    eosCondition.block(TEST_TIMEOUT_MS);

    Bitmap actualBitmap = capturingEncoderFactory.getLastBitmap();
    assertThat(actualBitmap).isNotNull();
    assertThat(
            getBitmapAveragePixelAbsoluteDifferenceArgb8888(
                expectedBitmap, actualBitmap, testName.getMethodName()))
        .isAtMost(MAXIMUM_AVERAGE_PIXEL_ABSOLUTE_DIFFERENCE);
  }

  @Test
  public void queueInputFrame_freesCapacityAndCallsWakeupListener() throws Exception {
    glEncoderFrameWriter.configure(TEST_ENCODING_FORMAT, Frame.USAGE_VIDEO_ENCODE);
    ConditionVariable wakeupCondition = new ConditionVariable();
    List<AsyncFrame> dequeuedFrames = new ArrayList<>();
    for (int i = 0; i < CAPACITY; i++) {
      dequeuedFrames.add(
          glEncoderFrameWriter.dequeueInputFrame(/* wakeupExecutor= */ directExecutor(), () -> {}));
    }
    AsyncFrame nullFrame =
        glEncoderFrameWriter.dequeueInputFrame(
            /* wakeupExecutor= */ directExecutor(), wakeupCondition::open);
    assertThat(nullFrame).isNull();

    AsyncFrame frameToQueue = dequeuedFrames.get(0);
    glEncoderFrameWriter.queueInputFrame(frameToQueue.frame, frameToQueue.acquireFence);
    glEncoderFrameWriter.signalEndOfStream();

    assertThat(wakeupCondition.block(TEST_TIMEOUT_MS)).isTrue();

    AsyncFrame freedFrame =
        glEncoderFrameWriter.dequeueInputFrame(/* wakeupExecutor= */ directExecutor(), () -> {});
    assertThat(freedFrame).isNotNull();
    if (freedFrame.acquireFence != null) {
      freedFrame.acquireFence.close();
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 28, maxSdkVersion = 32)
  public void queueInputFrame_queueMultipleFrames_recyclesBuffersAndSignalsFence()
      throws Exception {
    EGLDisplay eglDisplay = GlUtil.getDefaultEglDisplay();
    String extensions = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS);
    boolean syncFencesSupported = extensions != null && extensions.contains("EGL_KHR_fence_sync");
    glEncoderFrameWriter.configure(TEST_ENCODING_FORMAT, Frame.USAGE_VIDEO_ENCODE);
    List<HardwareBufferFrame> initialFrames = new ArrayList<>();
    Set<HardwareBuffer> initialBuffers = new HashSet<>();
    for (int i = 0; i < CAPACITY; i++) {
      AsyncFrame asyncFrame =
          glEncoderFrameWriter.dequeueInputFrame(
              /* wakeupExecutor= */ directExecutor(), /* wakeupListener= */ () -> {});
      HardwareBufferFrame frame = (HardwareBufferFrame) asyncFrame.frame;
      initialFrames.add(frame);
      initialBuffers.add(frame.getHardwareBuffer());
    }

    for (int i = 0; i < CAPACITY; i++) {
      glEncoderFrameWriter.queueInputFrame(
          initialFrames.get(i).buildUpon().setContentTimeUs(i * 33_333L).build(),
          /* writeCompleteFence= */ null);
    }
    List<AsyncFrame> recycledFrames = new ArrayList<>();
    try {
      for (int i = 0; i < CAPACITY; i++) {
        ConditionVariable wakeupCondition = new ConditionVariable();
        @Nullable AsyncFrame recycledFrame;
        while ((recycledFrame =
                glEncoderFrameWriter.dequeueInputFrame(
                    /* wakeupExecutor= */ directExecutor(),
                    /* wakeupListener= */ wakeupCondition::open))
            == null) {
          assertThat(wakeupCondition.block(TEST_TIMEOUT_MS)).isTrue();
          wakeupCondition.close();
        }
        recycledFrames.add(recycledFrame);
      }

      assertThat(errorException.get()).isNull();
      Set<HardwareBuffer> recycledBuffers = new HashSet<>();
      for (AsyncFrame recycledFrame : recycledFrames) {
        recycledBuffers.add(((HardwareBufferFrame) recycledFrame.frame).getHardwareBuffer());
        if (syncFencesSupported) {
          assertThat(recycledFrame.acquireFence).isNotNull();
        }
        if (recycledFrame.acquireFence != null) {
          // EGL signals the fence once the GL thread finishes drawing the frame.
          assertThat(recycledFrame.acquireFence.awaitMs(TEST_TIMEOUT_MS)).isTrue();
        }
      }
      assertThat(recycledBuffers).containsExactlyElementsIn(initialBuffers);
    } finally {
      for (AsyncFrame recycledFrame : recycledFrames) {
        if (recycledFrame.acquireFence != null) {
          recycledFrame.acquireFence.close();
        }
        ((HardwareBufferFrame) recycledFrame.frame).getHardwareBuffer().close();
      }
    }
  }

  @Test
  public void signalEndOfStream_notifiesEncoderAndListener() throws InterruptedException {
    glEncoderFrameWriter.configure(TEST_ENCODING_FORMAT, Frame.USAGE_VIDEO_ENCODE);

    glEncoderFrameWriter.signalEndOfStream();

    // Verify the listener received the callback.
    assertThat(eosCondition.block(TEST_TIMEOUT_MS)).isTrue();
    assertThat(endOfStreamSignaled.get()).isTrue();
    assertThat(errorException.get()).isNull();
  }

  private GlEncoderFrameWriter createGlEncoderFrameWriter(Codec.EncoderFactory encoderFactory) {
    GlEncoderFrameWriter.Listener listener =
        new GlEncoderFrameWriter.Listener() {
          @Override
          public void onEndOfStream() {
            endOfStreamSignaled.set(true);
            eosCondition.open();
          }

          @Override
          public void onError(VideoFrameProcessingException e) {
            errorException.set(e);
            errorCondition.open();
          }
        };

    return new GlEncoderFrameWriter(
        ApplicationProvider.getApplicationContext(),
        encoderFactory,
        listener,
        /* listenerExecutor= */ directExecutor(),
        new DefaultGlObjectsProvider(),
        MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor()),
        HardwareBufferJni.INSTANCE,
        /* logSessionId= */ null);
  }
}
