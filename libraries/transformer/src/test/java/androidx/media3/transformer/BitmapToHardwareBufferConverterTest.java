/*
 * Copyright 2026 The Android Open Source Project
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

import static androidx.media3.transformer.TransformerUtil.releaseIfNeeded;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.Gainmap;
import android.hardware.HardwareBuffer;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.video.HardwareBufferFrame;
import androidx.media3.common.video.SyncFenceWrapper;
import androidx.media3.effect.HardwareBufferJniWrapper;
import androidx.media3.test.utils.FakeHardwareBufferNativeHelpers;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/** Robolectric tests for {@link BitmapToHardwareBufferConverter}. */
@RunWith(AndroidJUnit4.class)
@Config(minSdk = 26) // HardwareBuffers only exist on API26+.
public final class BitmapToHardwareBufferConverterTest {

  private static final long TEST_TIMEOUT_MS = 5_000L;
  private static final int TEST_BITMAP_SIZE = 64;

  private BitmapToHardwareBufferConverter converter;
  private HardwareBufferJniWrapper mockJniWrapper;

  @Before
  public void setUp() {
    mockJniWrapper = mock(HardwareBufferJniWrapper.class);
    when(mockJniWrapper.nativeCopyBitmapToHardwareBuffer(any(), any())).thenReturn(true);

    converter = new BitmapToHardwareBufferConverter(mockJniWrapper);
  }

  @After
  public void tearDown() {
    if (converter != null) {
      converter.close();
    }
  }

  @Test
  public void convert_sameBitmap_reusesCachedFrame() {
    Bitmap bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888);

    HardwareBufferFrame frame1 = convert(bitmap);
    HardwareBufferFrame frame2 = convert(bitmap);

    assertThat(frame1.getHardwareBuffer()).isNotNull();
    assertThat(frame1.getHardwareBuffer()).isSameInstanceAs(frame2.getHardwareBuffer());

    releaseIfNeeded(frame1, /* releaseFence= */ null);
    releaseIfNeeded(frame2, /* releaseFence= */ null);
  }

  @Test
  public void convert_differentBitmap_createsNewFrame() {
    Bitmap bitmap1 = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888);
    Bitmap bitmap2 = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888);

    HardwareBufferFrame frame1 = convert(bitmap1);
    HardwareBufferFrame frame2 = convert(bitmap2);

    assertThat(frame1.getHardwareBuffer()).isNotNull();
    assertThat(frame2.getHardwareBuffer()).isNotNull();
    assertThat(frame1.getHardwareBuffer()).isNotSameInstanceAs(frame2.getHardwareBuffer());

    releaseIfNeeded(frame1, /* releaseFence= */ null);
    releaseIfNeeded(frame2, /* releaseFence= */ null);
  }

  @Test
  public void flush_withoutErrors_releasesCachedFrame() {
    Bitmap bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888);

    HardwareBufferFrame frame1 = convert(bitmap);
    converter.flush();
    HardwareBufferFrame frame2 = convert(bitmap);

    assertThat(frame1.getHardwareBuffer()).isNotNull();
    assertThat(frame2.getHardwareBuffer()).isNotNull();
    assertThat(frame1.getHardwareBuffer()).isNotSameInstanceAs(frame2.getHardwareBuffer());

    releaseIfNeeded(frame1, /* releaseFence= */ null);
    releaseIfNeeded(frame2, /* releaseFence= */ null);
  }

  @Test
  public void convert_nativeCopyFails_throwsIllegalStateException() {
    when(mockJniWrapper.nativeCopyBitmapToHardwareBuffer(any(), any())).thenReturn(false);
    Bitmap bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888);

    assertThrows(IllegalStateException.class, () -> convert(bitmap));
  }

  @Test
  @Config(minSdk = 28) // HardwareBuffer#isClosed was added in API 28.
  public void release_nonNullFenceAfterClose_awaitsAndClosesFenceFirst() throws Exception {
    Bitmap bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888);
    List<String> events = Collections.synchronizedList(new ArrayList<>());
    AtomicBoolean bufferClosedDuringAwait = new AtomicBoolean(/* initialValue= */ true);
    AtomicBoolean bufferClosedDuringFenceClose = new AtomicBoolean(/* initialValue= */ true);
    CountDownLatch fenceAwaitStarted = new CountDownLatch(1);
    CountDownLatch allowFenceSignal = new CountDownLatch(1);
    CountDownLatch onFrameReleasedLatch = new CountDownLatch(1);
    HardwareBufferFrame frame =
        (HardwareBufferFrame)
            converter.convert(
                bitmap,
                /* contentTimeUs= */ 0,
                new Format.Builder().build(),
                /* metadata= */ ImmutableMap.of(),
                directExecutor(),
                /* onFrameReleased= */ () -> {
                  events.add("on_frame_released");
                  onFrameReleasedLatch.countDown();
                });
    HardwareBuffer hardwareBuffer = checkNotNull(frame.getHardwareBuffer());
    SyncFenceWrapper releaseFence =
        SyncFenceWrapper.of(
            /* eglDisplayHandle= */ 1L,
            /* eglSyncHandle= */ 1L,
            new FakeHardwareBufferNativeHelpers() {
              @Override
              public boolean nativeClientWaitEglSync(
                  long displayHandle, long eglSyncHandle, long timeoutNs) {
                events.add("fence_await_started");
                fenceAwaitStarted.countDown();
                try {
                  boolean signaled = allowFenceSignal.await(TEST_TIMEOUT_MS, MILLISECONDS);
                  bufferClosedDuringAwait.set(hardwareBuffer.isClosed());
                  events.add("fence_await_finished");
                  return signaled;
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                  return false;
                }
              }

              @Override
              public void nativeDestroyEglSync(long displayHandle, long eglSyncHandle) {
                bufferClosedDuringFenceClose.set(hardwareBuffer.isClosed());
                events.add("fence_closed");
              }
            });
    converter.close();

    try {
      releaseIfNeeded(frame, releaseFence);

      assertThat(fenceAwaitStarted.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
      assertThat(onFrameReleasedLatch.getCount()).isEqualTo(1);
      assertThat(hardwareBuffer.isClosed()).isFalse();
      allowFenceSignal.countDown();

      assertThat(onFrameReleasedLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
    } finally {
      allowFenceSignal.countDown();
    }

    assertThat(bufferClosedDuringAwait.get()).isFalse();
    assertThat(bufferClosedDuringFenceClose.get()).isFalse();
    assertThat(hardwareBuffer.isClosed()).isTrue();
    assertThat(events)
        .containsExactly(
            "fence_await_started", "fence_await_finished", "fence_closed", "on_frame_released")
        .inOrder();
  }

  @Test
  @Config(minSdk = 34) // Gainmap was added in API 34.
  public void createFormat_withUltraHdrBitmap_setsImageJpegRAndSrgbTransfer() {
    Bitmap ultraHdrBitmap =
        Bitmap.createBitmap(TEST_BITMAP_SIZE, TEST_BITMAP_SIZE, Bitmap.Config.ARGB_8888);
    ultraHdrBitmap.setGainmap(
        new Gainmap(
            Bitmap.createBitmap(TEST_BITMAP_SIZE, TEST_BITMAP_SIZE, Bitmap.Config.ALPHA_8)));

    Format format = converter.createFormat(ultraHdrBitmap);

    assertThat(format.sampleMimeType).isEqualTo(MimeTypes.IMAGE_JPEG_R);
    assertThat(checkNotNull(format.colorInfo).colorTransfer).isEqualTo(C.COLOR_TRANSFER_SRGB);
  }

  @Test
  // BT2020_HLG and BT2020_PQ require API 34+, and Robolectric GraphicsJNI aborts on SDK 34.
  @Config(minSdk = 35)
  public void createFormat_withHdrColorSpace_mapsColorInfo() {
    Bitmap hlgBitmap =
        Bitmap.createBitmap(
            TEST_BITMAP_SIZE,
            TEST_BITMAP_SIZE,
            Bitmap.Config.RGBA_1010102,
            /* hasAlpha= */ true,
            ColorSpace.get(ColorSpace.Named.BT2020_HLG));
    Bitmap pqBitmap =
        Bitmap.createBitmap(
            TEST_BITMAP_SIZE,
            TEST_BITMAP_SIZE,
            Bitmap.Config.RGBA_1010102,
            /* hasAlpha= */ true,
            ColorSpace.get(ColorSpace.Named.BT2020_PQ));

    Format hlgFormat = converter.createFormat(hlgBitmap);
    Format pqFormat = converter.createFormat(pqBitmap);

    assertThat(hlgFormat.colorInfo)
        .isEqualTo(
            new ColorInfo.Builder()
                .setColorSpace(C.COLOR_SPACE_BT2020)
                .setColorRange(C.COLOR_RANGE_FULL)
                .setColorTransfer(C.COLOR_TRANSFER_HLG)
                .build());
    assertThat(pqFormat.colorInfo)
        .isEqualTo(
            new ColorInfo.Builder()
                .setColorSpace(C.COLOR_SPACE_BT2020)
                .setColorRange(C.COLOR_RANGE_FULL)
                .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                .build());
  }

  private HardwareBufferFrame convert(Bitmap bitmap) {
    return (HardwareBufferFrame)
        converter.convert(
            bitmap,
            /* contentTimeUs= */ 0,
            new Format.Builder().build(),
            /* metadata= */ ImmutableMap.of(),
            directExecutor(),
            /* onFrameReleased= */ () -> {});
  }
}
