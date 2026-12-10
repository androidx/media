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

import static androidx.media3.common.C.INDEX_UNSET;
import static androidx.media3.common.util.Util.getBytesFromHexString;
import static androidx.media3.common.video.Frame.KEY_HDR_ST2094_50_INFO;
import static androidx.media3.effect.DefaultGlFrameProcessor.BT2020_LINEAR;
import static androidx.media3.effect.DefaultGlFrameProcessor.KEY_TARGET_LOG2_HDR_HEADROOM;
import static androidx.media3.test.utils.BitmapPixelTestUtil.createFp16BitmapFromGlTexture;
import static androidx.media3.test.utils.BitmapPixelTestUtil.createFp16BitmapWithSolidColor;
import static androidx.media3.test.utils.BitmapPixelTestUtil.getBitmapAveragePixelAbsoluteDifferenceFp16;
import static androidx.test.core.app.ApplicationProvider.getApplicationContext;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeTrue;

import android.graphics.Bitmap;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import androidx.media3.common.Format;
import androidx.media3.common.GlObjectsProvider;
import androidx.media3.common.GlTextureInfo;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.GlUtil.GlException;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import com.google.common.collect.ImmutableMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Pixel and GPU lifecycle tests for {@link HagcGlTextureFrameProcessor}. */
@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 29)
public final class HagcGlTextureFrameProcessorPixelTest {

  private static final int WIDTH = 8;
  private static final int HEIGHT = 4;
  private static final float FP16_TOLERANCE = 2e-3f;
  // Custom HDR reference white 100 nits (203 / 100 = 2.03x scale), RWTM baseline headroom 3.0.
  private static final ImmutableMap<String, Object> CUSTOM_REF_WHITE_METADATA =
      ImmutableMap.of(
          KEY_HDR_ST2094_50_INFO,
          getBytesFromHexString("00C001F4753080"),
          KEY_TARGET_LOG2_HDR_HEADROOM,
          3.0f);

  @Rule public final GlTestRule glTestRule = new GlTestRule();

  private final ArrayDeque<Runnable> glExecutorTasks = new ArrayDeque<>();
  private final ArrayDeque<Runnable> wakeupTasks = new ArrayDeque<>();
  private final CapturingConsumer downstreamConsumer = new CapturingConsumer();

  private @MonotonicNonNull HagcGlTextureFrameProcessor processor;
  private @Nullable VideoFrameProcessingException reportedError;
  private int inputFramesReleased;
  private boolean wokenUp;

  @Before
  public void setUp() throws Exception {
    assumeTrue(
        "Device does not support OpenGL ES 3.0 FP16 rendering",
        glTestRule.isHighPrecisionRenderingSupported());
    processor =
        new HagcGlTextureFrameProcessor(
            getApplicationContext(),
            new DefaultGlObjectsProvider(),
            /* glExecutor= */ glExecutorTasks::add,
            /* errorConsumerExecutor= */ directExecutor(),
            /* errorConsumer= */ error -> reportedError = error);
    processor.setOutput(downstreamConsumer);
  }

  @After
  public void tearDown() throws Exception {
    try {
      if (processor != null) {
        processor.close();
      }
    } finally {
      downstreamConsumer.close();
      drain(glExecutorTasks);
    }
    assertThat(reportedError).isNull();
  }

  @Test
  public void queue_customHdrReferenceWhite_scalesRgbAndStripsHagcMetadata() throws Exception {
    GlTextureFrame inputFrame = createFrame(WIDTH, HEIGHT);
    // [0.5, 0.25, 0.125] * (203 / 100) = [1.015, 0.5075, 0.25375] -> FP16 [1.0146484, 0.5073242,
    // 0.2536621].
    Bitmap expected =
        createFp16BitmapWithSolidColor(
            WIDTH, HEIGHT, /* r= */ 1.0146484f, /* g= */ 0.5073242f, /* b= */ 0.2536621f);

    boolean queued =
        processor.queue(
            inputFrame, /* listenerExecutor= */ wakeupTasks::add, /* wakeupListener= */ () -> {});

    assertThat(queued).isTrue();
    assertThat(inputFramesReleased).isEqualTo(1);
    GlTextureFrame outputFrame = downstreamConsumer.receivedFrames.get(0);
    assertThat(
            getBitmapAveragePixelAbsoluteDifferenceFp16(
                expected, createFp16BitmapFromGlTexture(outputFrame.glTextureInfo)))
        .isAtMost(FP16_TOLERANCE);
    assertThat(outputFrame.format.colorInfo).isEqualTo(BT2020_LINEAR);
    assertThat(outputFrame.getMetadata()).containsExactly(KEY_TARGET_LOG2_HDR_HEADROOM, 3.0f);
  }

  @Test
  public void queue_poolFullAndResolutionChange_waitsForReleaseThenResizes() throws Exception {
    boolean unused =
        processor.queue(
            createFrame(WIDTH, HEIGHT),
            /* listenerExecutor= */ wakeupTasks::add,
            /* wakeupListener= */ () -> {});
    GlTextureFrame firstOutput = downstreamConsumer.receivedFrames.remove(0);
    int resizedWidth = WIDTH * 2;
    int resizedHeight = HEIGHT * 2;
    GlTextureFrame resizedInput = createFrame(resizedWidth, resizedHeight);

    // TexturePool capacity is 1, so queuing fails while firstOutput has not been released.
    boolean queuedWhileFull =
        processor.queue(
            resizedInput,
            /* listenerExecutor= */ wakeupTasks::add,
            /* wakeupListener= */ () -> wokenUp = true);
    int releasedWhileFull = inputFramesReleased;
    boolean firstTextureValid = GLES20.glIsTexture(firstOutput.glTextureInfo.texId);
    firstOutput.release(/* releaseFence= */ null);
    drain(glExecutorTasks);
    drain(wakeupTasks);
    boolean queuedAfterRelease =
        processor.queue(
            resizedInput, /* listenerExecutor= */ wakeupTasks::add, /* wakeupListener= */ () -> {});

    assertThat(queuedWhileFull).isFalse();
    assertThat(releasedWhileFull).isEqualTo(1);
    assertThat(firstTextureValid).isTrue();
    assertThat(wokenUp).isTrue();
    assertThat(queuedAfterRelease).isTrue();
    assertThat(inputFramesReleased).isEqualTo(2);
    GlTextureInfo resizedOutput = downstreamConsumer.receivedFrames.get(0).glTextureInfo;
    assertThat(resizedOutput.width).isEqualTo(resizedWidth);
    assertThat(resizedOutput.height).isEqualTo(resizedHeight);
  }

  @Test
  public void queue_whenCreateBuffersFails_throwsWithoutReleasingInputFrame() throws Exception {
    GlObjectsProvider failingGlObjectsProvider =
        new GlObjectsProvider() {
          private final DefaultGlObjectsProvider delegate = new DefaultGlObjectsProvider();

          @Override
          public EGLContext createEglContext(
              EGLDisplay eglDisplay, int openGlVersion, int[] configAttributes) throws GlException {
            return delegate.createEglContext(eglDisplay, openGlVersion, configAttributes);
          }

          @Override
          public EGLSurface createEglSurface(
              EGLDisplay eglDisplay,
              Object surface,
              int colorTransfer,
              boolean isEncoderInputSurface)
              throws GlException {
            return delegate.createEglSurface(
                eglDisplay, surface, colorTransfer, isEncoderInputSurface);
          }

          @Override
          public EGLSurface createFocusedPlaceholderEglSurface(
              EGLContext eglContext, EGLDisplay eglDisplay) throws GlException {
            return delegate.createFocusedPlaceholderEglSurface(eglContext, eglDisplay);
          }

          @Override
          public GlTextureInfo createBuffersForTexture(int texId, int width, int height)
              throws GlException {
            throw new GlException("createBuffersForTexture failed");
          }

          @Override
          public void release(EGLDisplay eglDisplay) throws GlException {
            delegate.release(eglDisplay);
          }
        };
    HagcGlTextureFrameProcessor failingProcessor =
        new HagcGlTextureFrameProcessor(
            getApplicationContext(),
            failingGlObjectsProvider,
            /* glExecutor= */ glExecutorTasks::add,
            /* errorConsumerExecutor= */ directExecutor(),
            /* errorConsumer= */ error -> reportedError = error);
    failingProcessor.setOutput(downstreamConsumer);
    GlTextureFrame inputFrame = createFrame(WIDTH, HEIGHT);

    try {
      assertThrows(
          VideoFrameProcessingException.class,
          () ->
              failingProcessor.queue(
                  inputFrame,
                  /* listenerExecutor= */ wakeupTasks::add,
                  /* wakeupListener= */ () -> {}));

      assertThat(inputFramesReleased).isEqualTo(0);
      assertThat(downstreamConsumer.receivedFrames).isEmpty();
    } finally {
      failingProcessor.close();
      inputFrame.release(/* releaseFence= */ null);
    }
  }

  private static void drain(ArrayDeque<Runnable> tasks) {
    while (!tasks.isEmpty()) {
      tasks.remove().run();
    }
  }

  private GlTextureFrame createFrame(int width, int height) throws GlException {
    int texId =
        glTestRule.createGlTextureFromBitmap(
            createFp16BitmapWithSolidColor(
                width, height, /* r= */ 0.5f, /* g= */ 0.25f, /* b= */ 0.125f));
    return new GlTextureFrame.Builder(
            new GlTextureInfo(
                texId, /* fboId= */ INDEX_UNSET, /* rboId= */ INDEX_UNSET, width, height),
            /* releaseTextureExecutor= */ directExecutor(),
            /* releaseTextureCallback= */ unused -> inputFramesReleased++)
        .setFormat(
            new Format.Builder()
                .setWidth(width)
                .setHeight(height)
                .setColorInfo(BT2020_LINEAR)
                .build())
        .setMetadata(CUSTOM_REF_WHITE_METADATA)
        .build();
  }

  private static final class CapturingConsumer implements GlTextureFrameConsumer {
    final List<GlTextureFrame> receivedFrames = new ArrayList<>();

    @Override
    public boolean queue(GlTextureFrame frame, Executor listenerExecutor, Runnable wakeupListener) {
      receivedFrames.add(frame);
      return true;
    }

    @Override
    public void signalEndOfStream() {}

    @Override
    public void close() {
      for (GlTextureFrame frame : receivedFrames) {
        frame.release(/* releaseFence= */ null);
      }
      receivedFrames.clear();
    }
  }
}
