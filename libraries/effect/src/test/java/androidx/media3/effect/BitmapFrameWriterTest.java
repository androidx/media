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

import static androidx.media3.effect.DefaultGlFrameProcessor.BT2020_HLG;
import static androidx.media3.effect.DefaultGlFrameProcessor.BT2020_LINEAR;
import static androidx.media3.effect.FrameProcessorUtils.RGBA_8888_BYTES_PER_PIXEL;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static org.junit.Assert.assertThrows;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.PixelFormat;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.video.Frame;
import androidx.media3.common.video.FrameWriter.Info;
import androidx.media3.common.video.ImagePlanesFrame;
import com.google.common.collect.ImmutableList;
import com.google.testing.junit.testparameterinjector.TestParameter;
import com.google.testing.junit.testparameterinjector.TestParameterValuesProvider;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Unit tests for {@link BitmapFrameWriter}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class BitmapFrameWriterTest {

  private static final int SIZE = 64;
  private static final Format DEFAULT_SDR_FORMAT =
      new Format.Builder()
          .setWidth(SIZE)
          .setHeight(SIZE)
          .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
          .build();

  private List<Bitmap> outputBitmaps;
  private BitmapFrameWriter bitmapFrameWriter;

  @Before
  public void setUp() {
    outputBitmaps = new ArrayList<>();
    bitmapFrameWriter =
        new BitmapFrameWriter(directExecutor(), /* bitmapConsumer= */ outputBitmaps::add);
  }

  @After
  public void tearDown() {
    bitmapFrameWriter.close();
  }

  @Test
  public void getInfo_withSupportedFormats_returnsTrue() {
    Info info = bitmapFrameWriter.getInfo();
    Format rgbaFormat =
        DEFAULT_SDR_FORMAT.buildUpon().setPixelFormat(PixelFormat.RGBA_8888).build();
    Format formatWithoutColorInfo =
        DEFAULT_SDR_FORMAT.buildUpon().setColorInfo(/* colorInfo= */ null).build();

    assertThat(info.isSupported(DEFAULT_SDR_FORMAT, /* usage= */ 0)).isTrue();
    assertThat(info.isSupported(rgbaFormat, /* usage= */ 0)).isTrue();
    assertThat(info.isSupported(formatWithoutColorInfo, /* usage= */ 0)).isTrue();
  }

  @Test
  public void getInfo_withUnsupportedFormat_returnsFalse(
      @TestParameter(valuesProvider = UnsupportedFormatProvider.class) Format unsupportedFormat) {
    assertThat(bitmapFrameWriter.getInfo().isSupported(unsupportedFormat, /* usage= */ 0))
        .isFalse();
  }

  @Test
  public void configure_withUnsupportedFormat_throwsIllegalArgumentException() {
    Format hdrFormat = DEFAULT_SDR_FORMAT.buildUpon().setColorInfo(BT2020_HLG).build();

    assertThrows(
        IllegalArgumentException.class,
        () -> bitmapFrameWriter.configure(hdrFormat, /* usage= */ 0));
  }

  @Test
  public void dequeueInputFrame_beforeConfigure_throwsIllegalStateException() {
    assertThrows(
        IllegalStateException.class,
        () ->
            bitmapFrameWriter.dequeueInputFrame(directExecutor(), /* wakeupListener= */ () -> {}));
  }

  @Test
  public void dequeueInputFrame_atCapacity_returnsNullAndNotifiesLatestWakeup() {
    bitmapFrameWriter.configure(DEFAULT_SDR_FORMAT, /* usage= */ 0);
    Frame frame =
        checkNotNull(
                bitmapFrameWriter.dequeueInputFrame(
                    directExecutor(), /* wakeupListener= */ () -> {}))
            .frame;
    AtomicInteger firstWakeupCount = new AtomicInteger();
    AtomicInteger secondWakeupCount = new AtomicInteger();

    assertThat(
            bitmapFrameWriter.dequeueInputFrame(
                directExecutor(), /* wakeupListener= */ firstWakeupCount::incrementAndGet))
        .isNull();
    assertThat(
            bitmapFrameWriter.dequeueInputFrame(
                directExecutor(), /* wakeupListener= */ secondWakeupCount::incrementAndGet))
        .isNull();
    bitmapFrameWriter.queueInputFrame(frame, /* writeCompleteFence= */ null);

    assertThat(firstWakeupCount.get()).isEqualTo(0);
    assertThat(secondWakeupCount.get()).isEqualTo(1);
    assertThat(
            bitmapFrameWriter.dequeueInputFrame(directExecutor(), /* wakeupListener= */ () -> {}))
        .isNotNull();
  }

  @Test
  public void queueInputFrame_copiesPixels() {
    bitmapFrameWriter.configure(DEFAULT_SDR_FORMAT, /* usage= */ 0);

    ImagePlanesFrame firstFrame =
        (ImagePlanesFrame)
            checkNotNull(
                    bitmapFrameWriter.dequeueInputFrame(
                        directExecutor(), /* wakeupListener= */ () -> {}))
                .frame;
    writeSolidColor(firstFrame, Color.RED);
    bitmapFrameWriter.queueInputFrame(firstFrame, /* writeCompleteFence= */ null);
    ImagePlanesFrame secondFrame =
        (ImagePlanesFrame)
            checkNotNull(
                    bitmapFrameWriter.dequeueInputFrame(
                        directExecutor(), /* wakeupListener= */ () -> {}))
                .frame;
    writeSolidColor(secondFrame, Color.BLUE);
    bitmapFrameWriter.queueInputFrame(secondFrame, /* writeCompleteFence= */ null);

    assertThat(firstFrame.getFormat().pixelFormat).isEqualTo(PixelFormat.RGBA_8888);
    assertThat(firstFrame.getPlanes().get(0).getRowStride())
        .isEqualTo(SIZE * RGBA_8888_BYTES_PER_PIXEL);
    assertThat(outputBitmaps).hasSize(2);
    assertThat(outputBitmaps.get(0).getPixel(/* x= */ 0, /* y= */ 0)).isEqualTo(Color.RED);
    assertThat(outputBitmaps.get(1).getPixel(/* x= */ 0, /* y= */ 0)).isEqualTo(Color.BLUE);
  }

  @Test
  public void configure_withSameDimensions_reusesBuffer() {
    bitmapFrameWriter.configure(DEFAULT_SDR_FORMAT, /* usage= */ 0);
    ImagePlanesFrame firstFrame =
        (ImagePlanesFrame)
            checkNotNull(
                    bitmapFrameWriter.dequeueInputFrame(
                        directExecutor(), /* wakeupListener= */ () -> {}))
                .frame;
    ByteBuffer firstBuffer = firstFrame.getPlanes().get(0).getBuffer();
    bitmapFrameWriter.queueInputFrame(firstFrame, /* writeCompleteFence= */ null);

    bitmapFrameWriter.configure(DEFAULT_SDR_FORMAT, /* usage= */ 0);
    ImagePlanesFrame secondFrame =
        (ImagePlanesFrame)
            checkNotNull(
                    bitmapFrameWriter.dequeueInputFrame(
                        directExecutor(), /* wakeupListener= */ () -> {}))
                .frame;

    assertThat(secondFrame.getPlanes().get(0).getBuffer()).isSameInstanceAs(firstBuffer);
  }

  @Test
  public void configure_withChangedDimensions_throwsIllegalArgumentException() {
    bitmapFrameWriter.configure(DEFAULT_SDR_FORMAT, /* usage= */ 0);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            bitmapFrameWriter.configure(
                DEFAULT_SDR_FORMAT.buildUpon().setWidth(SIZE * 2).build(), /* usage= */ 0));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            bitmapFrameWriter.configure(
                DEFAULT_SDR_FORMAT.buildUpon().setHeight(SIZE * 2).build(), /* usage= */ 0));
  }

  @Test
  public void configure_withDequeuedFrame_throwsIllegalStateException() {
    bitmapFrameWriter.configure(DEFAULT_SDR_FORMAT, /* usage= */ 0);
    checkNotNull(
        bitmapFrameWriter.dequeueInputFrame(directExecutor(), /* wakeupListener= */ () -> {}));

    assertThrows(
        IllegalStateException.class,
        () -> bitmapFrameWriter.configure(DEFAULT_SDR_FORMAT, /* usage= */ 0));
  }

  @Test
  public void queueInputFrame_invokesConsumerOnProvidedExecutor() {
    bitmapFrameWriter.close();
    List<Runnable> consumerTasks = new ArrayList<>();
    try (BitmapFrameWriter customBitmapFrameWriter =
        new BitmapFrameWriter(
            /* bitmapConsumerExecutor= */ consumerTasks::add,
            /* bitmapConsumer= */ outputBitmaps::add)) {
      customBitmapFrameWriter.configure(DEFAULT_SDR_FORMAT, /* usage= */ 0);
      Frame frame =
          checkNotNull(
                  customBitmapFrameWriter.dequeueInputFrame(
                      directExecutor(), /* wakeupListener= */ () -> {}))
              .frame;

      customBitmapFrameWriter.queueInputFrame(frame, /* writeCompleteFence= */ null);

      assertThat(outputBitmaps).isEmpty();
      assertThat(consumerTasks).hasSize(1);
      consumerTasks.get(0).run();
      assertThat(outputBitmaps).hasSize(1);
    }
  }

  private static void writeSolidColor(ImagePlanesFrame frame, int color) {
    Bitmap bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
    bitmap.eraseColor(color);
    ByteBuffer buffer = frame.getPlanes().get(0).getBuffer();
    bitmap.copyPixelsToBuffer(buffer);
    buffer.rewind();
  }

  private static final class UnsupportedFormatProvider extends TestParameterValuesProvider {
    private static final ColorInfo BT2020_PQ =
        new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorTransfer(C.COLOR_TRANSFER_ST2084)
            .build();

    @Override
    protected ImmutableList<?> provideValues(TestParameterValuesProvider.Context context) {
      return ImmutableList.of(
          value(DEFAULT_SDR_FORMAT.buildUpon().setColorInfo(BT2020_HLG).build())
              .withName("bt2020Hlg"),
          value(DEFAULT_SDR_FORMAT.buildUpon().setColorInfo(BT2020_PQ).build())
              .withName("bt2020Pq"),
          value(DEFAULT_SDR_FORMAT.buildUpon().setColorInfo(BT2020_LINEAR).build())
              .withName("bt2020Linear"),
          value(DEFAULT_SDR_FORMAT.buildUpon().setPixelFormat(ImageFormat.YV12).build())
              .withName("yv12PixelFormat"),
          value(DEFAULT_SDR_FORMAT.buildUpon().setWidth(/* width= */ 0).build())
              .withName("zeroWidth"),
          value(DEFAULT_SDR_FORMAT.buildUpon().setHeight(/* height= */ 0).build())
              .withName("zeroHeight"));
    }
  }
}
