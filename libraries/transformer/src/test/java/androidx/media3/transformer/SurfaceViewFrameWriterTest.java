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

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertThrows;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.ImageFormat;
import android.hardware.HardwareBuffer;
import android.view.SurfaceView;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.video.DefaultHardwareBufferFrame;
import androidx.media3.common.video.DefaultImagePlanesFrame;
import androidx.media3.common.video.DefaultImagePlanesFrame.DefaultPlane;
import androidx.media3.common.video.Frame;
import androidx.media3.common.video.SurfaceHolderFrameWriter;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/** Unit tests for {@link SurfaceViewFrameWriter}. */
@RunWith(AndroidJUnit4.class)
@Config(minSdk = 35)
public final class SurfaceViewFrameWriterTest {

  private static final int WIDTH = 64;
  private static final int HEIGHT = 48;
  private static final Format SDR_FORMAT =
      new Format.Builder()
          .setWidth(WIDTH)
          .setHeight(HEIGHT)
          .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
          .build();

  private SurfaceViewFrameWriter frameWriter;
  private CountDownLatch onEndedLatch;

  @Before
  public void setUp() {
    onEndedLatch = new CountDownLatch(1);
    SurfaceHolderFrameWriter.Listener listener =
        new SurfaceHolderFrameWriter.Listener() {
          @Override
          public void onFrameAboutToBeRendered(
              long presentationTimeUs, long releaseTimeNs, Format format) {}

          @Override
          public void onError(VideoFrameProcessingException videoFrameProcessingException) {
            throw new AssertionError(videoFrameProcessingException);
          }

          @Override
          public void onEnded() {
            onEndedLatch.countDown();
          }
        };
    frameWriter = new SurfaceViewFrameWriter(listener, /* listenerExecutor= */ directExecutor());
  }

  @After
  public void tearDown() {
    frameWriter.close();
  }

  @Test
  public void configure_afterClose_throwsIllegalStateException() {
    frameWriter.close();

    assertThrows(
        IllegalStateException.class,
        () -> frameWriter.configure(SDR_FORMAT, Frame.USAGE_GPU_COLOR_OUTPUT));
  }

  @Test
  public void setSurfaceView_afterClose_doesNotRegisterCallback() {
    SurfaceView surfaceView = new SurfaceView(ApplicationProvider.getApplicationContext());
    frameWriter.close();

    frameWriter.setSurfaceView(surfaceView);

    assertThat(shadowOf(surfaceView).getFakeSurfaceHolder().getCallbacks()).isEmpty();
  }

  @Test
  public void dequeueInputFrame_beforeConfigure_throwsIllegalStateException() {
    Executor wakeupExecutor = directExecutor();

    assertThrows(
        IllegalStateException.class,
        () -> frameWriter.dequeueInputFrame(wakeupExecutor, /* wakeupListener= */ () -> {}));
  }

  @Test
  public void queueInputFrame_nonHardwareBufferFrame_throwsIllegalArgumentException() {
    Format yuvFormat = SDR_FORMAT.buildUpon().setPixelFormat(ImageFormat.YV12).build();
    DefaultImagePlanesFrame frame =
        new DefaultImagePlanesFrame.Builder(
                ImmutableList.of(
                    new DefaultPlane(
                        ByteBuffer.allocateDirect(WIDTH * HEIGHT),
                        /* rowStride= */ WIDTH,
                        /* pixelStride= */ 1)),
                yuvFormat)
            .build();

    assertThrows(
        IllegalArgumentException.class,
        () -> frameWriter.queueInputFrame(frame, /* writeCompleteFence= */ null));
  }

  @Test
  public void queueInputFrame_nonLongDisplayTime_throwsIllegalArgumentException() {
    try (HardwareBuffer hardwareBuffer =
        HardwareBuffer.create(
            WIDTH,
            HEIGHT,
            HardwareBuffer.RGBA_8888,
            /* layers= */ 1,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)) {
      DefaultHardwareBufferFrame frame =
          new DefaultHardwareBufferFrame.Builder(hardwareBuffer)
              .setFormat(SDR_FORMAT)
              .setMetadata(ImmutableMap.of(Frame.KEY_DISPLAY_TIME_NS, 1))
              .build();

      assertThrows(
          IllegalArgumentException.class,
          () -> frameWriter.queueInputFrame(frame, /* writeCompleteFence= */ null));
    }
  }

  @Test
  public void queueInputFrame_nonByteArrayHagc_throwsIllegalArgumentException() {
    try (HardwareBuffer hardwareBuffer =
        HardwareBuffer.create(
            WIDTH,
            HEIGHT,
            HardwareBuffer.RGBA_8888,
            /* layers= */ 1,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)) {
      DefaultHardwareBufferFrame frame =
          new DefaultHardwareBufferFrame.Builder(hardwareBuffer)
              .setFormat(SDR_FORMAT)
              .setMetadata(ImmutableMap.of(Frame.KEY_HDR_ST2094_50_INFO, "notBytes"))
              .build();

      assertThrows(
          IllegalArgumentException.class,
          () -> frameWriter.queueInputFrame(frame, /* writeCompleteFence= */ null));
    }
  }

  @Test
  public void signalEndOfStream_whileOpen_notifiesListener() throws InterruptedException {
    frameWriter.signalEndOfStream();
    boolean ended = onEndedLatch.await(/* timeout= */ 5, /* unit= */ SECONDS);

    assertThat(ended).isTrue();
  }

  @Test
  public void signalEndOfStream_afterClose_doesNotNotifyListener() {
    frameWriter.close();

    frameWriter.signalEndOfStream();

    assertThat(onEndedLatch.getCount()).isEqualTo(1);
  }
}
