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

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static org.junit.Assert.assertThrows;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.ImageFormat;
import android.hardware.HardwareBuffer;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.SurfaceHolder;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.video.DefaultImagePlanesFrame.DefaultPlane;
import androidx.media3.common.video.SurfaceHolderFrameWriter.Listener;
import androidx.media3.test.utils.FakeHardwareBufferNativeHelpers;
import androidx.media3.test.utils.ImageReaderSurfaceHolder;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import java.nio.ByteBuffer;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/** Unit tests for {@link SurfaceHolderFrameWriter}. */
@RunWith(AndroidJUnit4.class)
public final class SurfaceHolderFrameWriterTest {

  private static final int WIDTH = 640;
  private static final int HEIGHT = 480;

  private static final ColorInfo PQ_COLOR_INFO =
      new ColorInfo.Builder()
          .setColorSpace(C.COLOR_SPACE_BT2020)
          .setColorRange(C.COLOR_RANGE_LIMITED)
          .setColorTransfer(C.COLOR_TRANSFER_ST2084)
          .build();

  private static final ColorInfo HLG_COLOR_INFO =
      new ColorInfo.Builder()
          .setColorSpace(C.COLOR_SPACE_BT2020)
          .setColorRange(C.COLOR_RANGE_LIMITED)
          .setColorTransfer(C.COLOR_TRANSFER_HLG)
          .build();

  private static final Format DEFAULT_FORMAT =
      new Format.Builder()
          .setWidth(WIDTH)
          .setHeight(HEIGHT)
          .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
          .build();

  private ImageReaderSurfaceHolder surfaceHolder;
  private SurfaceHolderFrameWriter frameWriter;
  private AtomicBoolean onEnded;
  private Executor executor;
  private HandlerThread callbackThread;
  private Listener listener;
  private FakeHardwareBufferNativeHelpers hardwareBufferNativeHelpers;

  @Before
  public void setUp() {
    callbackThread = new HandlerThread("SurfaceHolderCallbackThread");
    callbackThread.start();
    Handler callbackHandler = new Handler(callbackThread.getLooper());
    surfaceHolder = new ImageReaderSurfaceHolder(callbackHandler);
    hardwareBufferNativeHelpers = new FakeHardwareBufferNativeHelpers();
    onEnded = new AtomicBoolean();
    executor = directExecutor();
    listener =
        new Listener() {
          @Override
          public void onFrameAboutToBeRendered(
              long presentationTimeUs, long releaseTimeNs, Format format) {}

          @Override
          public void onError(VideoFrameProcessingException videoFrameProcessingException) {}

          @Override
          public void onEnded() {
            onEnded.set(true);
          }
        };
    frameWriter =
        SurfaceHolderFrameWriter.create(
            surfaceHolder, executor, listener, executor, hardwareBufferNativeHelpers);
  }

  @After
  public void tearDown() {
    // The frameWriter must be closed before the surfaceHolder it is using.
    if (frameWriter != null) {
      frameWriter.close();
    }
    if (surfaceHolder != null) {
      surfaceHolder.close();
    }
    if (callbackThread != null) {
      callbackThread.quitSafely();
    }
  }

  @Test
  public void dequeueInputFrame_withoutConfigure_throwsIllegalStateException() {
    assertThrows(
        IllegalStateException.class, () -> frameWriter.dequeueInputFrame(executor, () -> {}));
  }

  @Test
  public void configure_invalidHeight_throwsIllegalArgumentException() {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(0)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();

    assertThrows(
        IllegalArgumentException.class, () -> frameWriter.configure(format, /* usage= */ 0));
  }

  @Test
  public void configure_invalidWidth_throwsIllegalArgumentException() {
    Format format =
        new Format.Builder()
            .setWidth(0)
            .setHeight(HEIGHT)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();

    assertThrows(
        IllegalArgumentException.class, () -> frameWriter.configure(format, /* usage= */ 0));
  }

  @Test
  public void configure_invalidColorInfo_throwsIllegalArgumentException() {
    Format format =
        new Format.Builder().setWidth(WIDTH).setHeight(HEIGHT).setColorInfo(null).build();

    assertThrows(
        IllegalArgumentException.class, () -> frameWriter.configure(format, /* usage= */ 0));
  }

  @Test
  @Config(maxSdk = 27)
  public void configure_nonYv12PixelFormatBelowApi28_throwsIllegalArgumentException() {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setPixelFormat(HardwareBuffer.RGB_565)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();

    assertThrows(
        IllegalArgumentException.class, () -> frameWriter.configure(format, /* usage= */ 0));
  }

  @Test
  public void queueInputFrame_withInvalidFrameType_throwsIllegalArgumentException() {
    // SurfaceHolderFrameWriter requires DefaultImagePlanesFrame below API 28, or
    // DefaultHardwareBufferFrame on API 28 and above.
    Frame invalidFrame =
        new Frame() {
          @Override
          public Format getFormat() {
            return DEFAULT_FORMAT;
          }

          @Override
          public ImmutableMap<String, Object> getMetadata() {
            return ImmutableMap.of();
          }

          @Override
          public long getContentTimeUs() {
            return 0;
          }
        };
    frameWriter.configure(DEFAULT_FORMAT, /* usage= */ 0);

    assertThrows(
        IllegalArgumentException.class,
        () -> frameWriter.queueInputFrame(invalidFrame, /* writeCompleteFence= */ null));
  }

  @Test
  @Config(minSdk = 28)
  public void queueInputFrame_withImagePlanesFrameOnApi28AndAbove_throwsIllegalArgumentException() {
    DefaultImagePlanesFrame imagePlanesFrame =
        new DefaultImagePlanesFrame.Builder(
                ImmutableList.of(
                    new DefaultPlane(
                        ByteBuffer.allocateDirect(1), /* rowStride= */ 1, /* pixelStride= */ 1)),
                DEFAULT_FORMAT.buildUpon().setPixelFormat(ImageFormat.YV12).build())
            .build();
    frameWriter.configure(DEFAULT_FORMAT, /* usage= */ 0);

    assertThrows(
        IllegalArgumentException.class,
        () -> frameWriter.queueInputFrame(imagePlanesFrame, /* writeCompleteFence= */ null));
  }

  @Test
  @Config(minSdk = 26, maxSdk = 27)
  public void queueInputFrame_withHardwareBufferFrameBelowApi28_throwsIllegalArgumentException() {
    try (HardwareBuffer hardwareBuffer =
        HardwareBuffer.create(
            WIDTH,
            HEIGHT,
            HardwareBuffer.RGBA_8888,
            /* layers= */ 1,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)) {
      DefaultHardwareBufferFrame hardwareBufferFrame =
          new DefaultHardwareBufferFrame.Builder(hardwareBuffer).setFormat(DEFAULT_FORMAT).build();
      frameWriter.configure(DEFAULT_FORMAT, /* usage= */ 0);

      assertThrows(
          IllegalArgumentException.class,
          () -> frameWriter.queueInputFrame(hardwareBufferFrame, /* writeCompleteFence= */ null));
    }
  }

  @Test
  @Config(sdk = 33)
  public void configure_propagatesPixelFormat() {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setPixelFormat(HardwareBuffer.RGB_565)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();

    frameWriter.configure(format, /* usage= */ 0);
    shadowOf(callbackThread.getLooper()).idle();

    assertThat(surfaceHolder.imageReader).isNotNull();
    assertThat(surfaceHolder.imageReader.getImageFormat()).isEqualTo(HardwareBuffer.RGB_565);
  }

  @Test
  @Config(maxSdk = 33)
  public void getInfo_hdrFormatBelowApi34_returnsFalse() {
    Format pqFormat =
        new Format.Builder().setWidth(WIDTH).setHeight(HEIGHT).setColorInfo(PQ_COLOR_INFO).build();
    Format hlgFormat =
        new Format.Builder().setWidth(WIDTH).setHeight(HEIGHT).setColorInfo(HLG_COLOR_INFO).build();

    assertThat(frameWriter.getInfo().isSupported(pqFormat, /* usage= */ 0L)).isFalse();
    assertThat(frameWriter.getInfo().isSupported(hlgFormat, /* usage= */ 0L)).isFalse();
  }

  @Test
  @Config(maxSdk = 32)
  public void getInfo_hdrFormatWithRgba8888PixelFormatBelowApi33_returnsFalse() {
    Format pqFormat =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(PQ_COLOR_INFO)
            .setPixelFormat(HardwareBuffer.RGBA_8888)
            .build();
    Format hlgFormat =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setColorInfo(HLG_COLOR_INFO)
            .setPixelFormat(HardwareBuffer.RGBA_8888)
            .build();

    assertThat(frameWriter.getInfo().isSupported(pqFormat, /* usage= */ 0L)).isFalse();
    assertThat(frameWriter.getInfo().isSupported(hlgFormat, /* usage= */ 0L)).isFalse();
  }

  @Test
  @Config(sdk = 34)
  public void getInfo_hdrFormatOnApi34_returnsTrue() {
    Format pqFormat =
        new Format.Builder().setWidth(WIDTH).setHeight(HEIGHT).setColorInfo(PQ_COLOR_INFO).build();
    Format hlgFormat =
        new Format.Builder().setWidth(WIDTH).setHeight(HEIGHT).setColorInfo(HLG_COLOR_INFO).build();

    assertThat(frameWriter.getInfo().isSupported(pqFormat, /* usage= */ 0L)).isTrue();
    assertThat(frameWriter.getInfo().isSupported(hlgFormat, /* usage= */ 0L)).isTrue();
  }

  @Test
  @Config(sdk = 33)
  public void getInfo_rgba1010102PixelFormatOnApi33_returnsFalse() {
    Format format = DEFAULT_FORMAT.buildUpon().setPixelFormat(HardwareBuffer.RGBA_1010102).build();

    assertThat(frameWriter.getInfo().isSupported(format, /* usage= */ 0L)).isFalse();
  }

  @Test
  @Config(sdk = 34)
  public void getInfo_rgba1010102PixelFormatOnApi34_returnsTrue() {
    Format format = DEFAULT_FORMAT.buildUpon().setPixelFormat(HardwareBuffer.RGBA_1010102).build();

    assertThat(frameWriter.getInfo().isSupported(format, /* usage= */ 0L)).isTrue();
  }

  @Test
  @Config(sdk = 33)
  public void getInfo_rgbaFp16PixelFormatOnApi33_returnsFalse() {
    Format format = DEFAULT_FORMAT.buildUpon().setPixelFormat(HardwareBuffer.RGBA_FP16).build();

    assertThat(frameWriter.getInfo().isSupported(format, /* usage= */ 0L)).isFalse();
  }

  @Test
  @Config(sdk = 34)
  public void getInfo_rgbaFp16PixelFormatOnApi34_returnsTrue() {
    Format format = DEFAULT_FORMAT.buildUpon().setPixelFormat(HardwareBuffer.RGBA_FP16).build();

    assertThat(frameWriter.getInfo().isSupported(format, /* usage= */ 0L)).isTrue();
  }

  @Test
  @Config(sdk = 33)
  public void configure_hdrFormatOnApi33_throwsIllegalArgumentException() {
    Format pqFormat =
        new Format.Builder().setWidth(WIDTH).setHeight(HEIGHT).setColorInfo(PQ_COLOR_INFO).build();

    assertThrows(
        IllegalArgumentException.class, () -> frameWriter.configure(pqFormat, /* usage= */ 0));
  }

  @Test
  public void getInfo_sdrFormat_returnsTrue() {
    assertThat(frameWriter.getInfo().isSupported(DEFAULT_FORMAT, /* usage= */ 0L)).isTrue();
  }

  @Test
  public void signalEndOfStream_notifiesListener() {
    frameWriter.signalEndOfStream();

    assertThat(onEnded.get()).isTrue();
  }

  @Test
  @Config(minSdk = 33) // Robolectric's ImageWriter.newInstance() fails below API 33.
  public void setSurfaceHolder_sameHolderAfterConfigure_doesNotTriggerSurfaceChanged() {
    frameWriter.configure(DEFAULT_FORMAT, /* usage= */ 0);
    shadowOf(callbackThread.getLooper()).idle();
    AtomicInteger surfaceChangedCount = new AtomicInteger();
    surfaceHolder.addCallback(
        new SurfaceHolder.Callback() {
          @Override
          public void surfaceCreated(SurfaceHolder holder) {}

          @Override
          public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            surfaceChangedCount.incrementAndGet();
          }

          @Override
          public void surfaceDestroyed(SurfaceHolder holder) {}
        });

    frameWriter.setSurfaceHolder(surfaceHolder);
    shadowOf(callbackThread.getLooper()).idle();

    assertThat(surfaceChangedCount.get()).isEqualTo(0);
  }

  @Test
  @Config(maxSdk = 27)
  public void getInfo_nonYv12PixelFormatBelowApi28_returnsFalse() {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setPixelFormat(HardwareBuffer.RGB_565)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();

    assertThat(frameWriter.getInfo().isSupported(format, /* usage= */ 0L)).isFalse();
  }

  @Test
  @Config(maxSdk = 27)
  public void getInfo_yv12PixelFormatBelowApi28_returnsTrue() {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setPixelFormat(ImageFormat.YV12)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();

    assertThat(frameWriter.getInfo().isSupported(format, /* usage= */ 0L)).isTrue();
  }

  @Test
  @Config(maxSdk = 27)
  public void create_withNativeHelpersBelowApi28_doesNotThrow() {
    try (SurfaceHolderFrameWriter writer =
        SurfaceHolderFrameWriter.create(
            surfaceHolder, executor, listener, executor, hardwareBufferNativeHelpers)) {
      assertThat(writer).isNotNull();
    }
  }

  @Test
  @Config(maxSdk = 32)
  public void create_withoutNativeHelpersBelowApi33_throwsIllegalStateException() {
    assertThrows(
        IllegalStateException.class,
        () -> SurfaceHolderFrameWriter.create(surfaceHolder, executor, listener, executor));
  }

  @Test
  @Config(minSdk = 33)
  public void create_withoutNativeHelpersOnApi33AndAbove_doesNotThrow() {
    try (SurfaceHolderFrameWriter writer =
        SurfaceHolderFrameWriter.create(surfaceHolder, executor, listener, executor)) {
      assertThat(writer).isNotNull();
    }
  }

  @Test
  @Config(maxSdk = 32)
  public void getInfo_p010PixelFormatBelowApi33_returnsFalse() {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setPixelFormat(HardwareBuffer.YCBCR_P010)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();

    assertThat(frameWriter.getInfo().isSupported(format, /* usage= */ 0L)).isFalse();
  }

  @Test
  @Config(minSdk = 33)
  public void getInfo_p010PixelFormatOnApi33AndAbove_returnsTrue() {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setPixelFormat(HardwareBuffer.YCBCR_P010)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();

    assertThat(frameWriter.getInfo().isSupported(format, /* usage= */ 0L)).isTrue();
  }

  @Test
  @Config(sdk = 33)
  public void configure_hlgP010OnApi33_throwsIllegalArgumentException() {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setPixelFormat(HardwareBuffer.YCBCR_P010)
            .setColorInfo(HLG_COLOR_INFO)
            .build();

    assertThrows(
        IllegalArgumentException.class, () -> frameWriter.configure(format, /* usage= */ 0));
  }

  @Test
  @Config(minSdk = 33)
  public void configure_p010PixelFormatOnApi33AndAbove_propagatesPixelFormat() {
    Format format =
        new Format.Builder()
            .setWidth(WIDTH)
            .setHeight(HEIGHT)
            .setPixelFormat(HardwareBuffer.YCBCR_P010)
            .setColorInfo(PQ_COLOR_INFO)
            .build();

    frameWriter.configure(format, /* usage= */ Frame.USAGE_CPU_WRITE_OFTEN);
    shadowOf(callbackThread.getLooper()).idle();

    assertThat(surfaceHolder.imageReader).isNotNull();
    assertThat(surfaceHolder.imageReader.getImageFormat()).isEqualTo(HardwareBuffer.YCBCR_P010);
  }
}
