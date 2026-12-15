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
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.junit.Assert.assertThrows;

import android.hardware.HardwareBuffer;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.test.utils.FakeHardwareBufferNativeHelpers;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/** Unit tests for {@link HardwareBufferPool}. */
@RunWith(AndroidJUnit4.class)
@Config(minSdk = 26)
public final class HardwareBufferPoolTest {

  private static final int CAPACITY = 5;
  private static final int TEST_TIMEOUT_MS = 500;
  private static final Format DEFAULT_FORMAT =
      new Format.Builder()
          .setWidth(100)
          .setHeight(100)
          .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
          .build();
  private static final long DEFAULT_USAGE = Frame.USAGE_GPU_SAMPLED_IMAGE;

  @Test
  public void get_upToCapacity_createsNewFrames() {
    HardwareBufferPool pool = new HardwareBufferPool(CAPACITY);
    Set<HardwareBuffer> seenBuffers = new HashSet<>();

    for (int i = 0; i < CAPACITY; i++) {
      HardwareBufferPool.HardwareBufferWithFence result =
          pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});

      assertThat(result).isNotNull();
      HardwareBuffer buffer = result.hardwareBuffer;
      assertThat(buffer).isNotNull();
      assertThat(buffer.getWidth()).isEqualTo(100);
      assertThat(buffer.getHeight()).isEqualTo(100);
      assertThat(buffer.getFormat()).isEqualTo(HardwareBuffer.RGBA_8888);
      assertThat(seenBuffers).doesNotContain(buffer);

      seenBuffers.add(buffer);
    }

    for (HardwareBuffer buffer : seenBuffers) {
      buffer.close();
    }
  }

  @Test
  public void get_afterRecycle_reusesBufferForSameFormat() {
    HardwareBufferPool pool = new HardwareBufferPool(CAPACITY);

    HardwareBufferPool.HardwareBufferWithFence result1 =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
    HardwareBuffer buffer1 = result1.hardwareBuffer;
    pool.recycle(buffer1, result1.acquireFence);

    HardwareBufferPool.HardwareBufferWithFence result2 =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});

    assertThat(result2.hardwareBuffer).isSameInstanceAs(buffer1);

    result2.hardwareBuffer.close();
  }

  @Test
  public void get_afterRecycleWithFenceAtCapacity_returnsBufferWithAcquireFence() {
    HardwareBufferPool pool = new HardwareBufferPool(/* capacity= */ 1);
    List<Long> destroyedSyncHandles = new ArrayList<>();
    try (HardwareBuffer buffer1 =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {}).hardwareBuffer) {
      SyncFenceWrapper fence = createFence(/* syncHandle= */ 1L, destroyedSyncHandles);
      pool.recycle(buffer1, fence);

      HardwareBufferPool.HardwareBufferWithFence result2 =
          pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});

      assertThat(result2.hardwareBuffer).isSameInstanceAs(buffer1);
      assertThat(result2.acquireFence).isSameInstanceAs(fence);
      assertThat(destroyedSyncHandles).isEmpty();
      fence.close();
    }
  }

  @Test
  public void get_afterRecycleWithFenceBelowCapacity_allocatesUpToCapacityThenReusesFifo() {
    HardwareBufferPool pool = new HardwareBufferPool(/* capacity= */ 2);
    List<Long> destroyedSyncHandles = new ArrayList<>();
    try (HardwareBuffer buffer1 =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {}).hardwareBuffer) {
      SyncFenceWrapper fence1 = createFence(/* syncHandle= */ 1L, destroyedSyncHandles);
      pool.recycle(buffer1, fence1);

      HardwareBufferPool.HardwareBufferWithFence result2 =
          pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
      try (HardwareBuffer buffer2 = result2.hardwareBuffer) {
        SyncFenceWrapper fence2 = createFence(/* syncHandle= */ 2L, destroyedSyncHandles);
        pool.recycle(buffer2, fence2);
        HardwareBufferPool.HardwareBufferWithFence result3 =
            pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
        HardwareBufferPool.HardwareBufferWithFence result4 =
            pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});

        assertThat(buffer2).isNotSameInstanceAs(buffer1);
        assertThat(result2.acquireFence).isNull();
        assertThat(result3.hardwareBuffer).isSameInstanceAs(buffer1);
        assertThat(result3.acquireFence).isSameInstanceAs(fence1);
        assertThat(result4.hardwareBuffer).isSameInstanceAs(buffer2);
        assertThat(result4.acquireFence).isSameInstanceAs(fence2);
        assertThat(destroyedSyncHandles).isEmpty();
        fence1.close();
        fence2.close();
      }
    }
  }

  @Test
  public void get_differentFormatWithFence_closesIncompatibleBufferAndFence() {
    HardwareBufferPool pool = new HardwareBufferPool(CAPACITY);
    List<Long> destroyedSyncHandles = new ArrayList<>();
    Format format2 = DEFAULT_FORMAT.buildUpon().setWidth(DEFAULT_FORMAT.width * 2).build();
    HardwareBuffer buffer1 =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {}).hardwareBuffer;
    SyncFenceWrapper fence = createFence(/* syncHandle= */ 1L, destroyedSyncHandles);
    pool.recycle(buffer1, fence);

    try (HardwareBuffer buffer2 =
        pool.get(format2, DEFAULT_USAGE, /* wakeupListener= */ () -> {}).hardwareBuffer) {
      assertThat(buffer2).isNotSameInstanceAs(buffer1);
      assertThat(buffer1.isClosed()).isTrue();
      assertThat(destroyedSyncHandles).containsExactly(1L);
    }
  }

  @Test
  public void recycle_alreadyRecycledBufferWithFence_closesNewFence() {
    HardwareBufferPool pool = new HardwareBufferPool(/* capacity= */ 1);
    List<Long> destroyedSyncHandles = new ArrayList<>();
    try (HardwareBuffer buffer =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {}).hardwareBuffer) {
      SyncFenceWrapper fence1 = createFence(/* syncHandle= */ 1L, destroyedSyncHandles);
      pool.recycle(buffer, fence1);
      SyncFenceWrapper fence2 = createFence(/* syncHandle= */ 2L, destroyedSyncHandles);

      // The first recycled fence is kept for reuse; fences recycled with an already-pooled buffer
      // are closed.
      pool.recycle(buffer, fence2);
      HardwareBufferPool.HardwareBufferWithFence result =
          pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});

      assertThat(destroyedSyncHandles).containsExactly(2L);
      assertThat(result.acquireFence).isSameInstanceAs(fence1);
      fence1.close();
    }
  }

  @Test
  public void recycle_afterReleaseWithFence_closesBufferAndFence() {
    HardwareBufferPool pool = new HardwareBufferPool(CAPACITY);
    List<Long> destroyedSyncHandles = new ArrayList<>();
    HardwareBuffer buffer =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {}).hardwareBuffer;
    pool.release();
    assertThat(buffer.isClosed()).isFalse();
    SyncFenceWrapper fence = createFence(/* syncHandle= */ 1L, destroyedSyncHandles);

    pool.recycle(buffer, fence);

    assertThat(buffer.isClosed()).isTrue();
    assertThat(destroyedSyncHandles).containsExactly(1L);
  }

  @Test
  public void release_closesPooledAcquireFences() {
    HardwareBufferPool pool = new HardwareBufferPool(CAPACITY);
    List<Long> destroyedSyncHandles = new ArrayList<>();
    HardwareBufferPool.HardwareBufferWithFence result =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
    SyncFenceWrapper fence = createFence(/* syncHandle= */ 1L, destroyedSyncHandles);
    pool.recycle(result.hardwareBuffer, fence);

    pool.release();

    assertThat(result.hardwareBuffer.isClosed()).isTrue();
    assertThat(destroyedSyncHandles).containsExactly(1L);
  }

  @Test
  public void get_afterRecycle_createsNewBufferForDifferentFormat() {
    HardwareBufferPool pool = new HardwareBufferPool(CAPACITY);
    Format format2 =
        new Format.Builder()
            .setWidth(200)
            .setHeight(200)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();

    HardwareBufferPool.HardwareBufferWithFence result1 =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
    HardwareBuffer buffer1 = result1.hardwareBuffer;
    pool.recycle(buffer1, result1.acquireFence);

    // Mismatched dimensions should trigger a new allocation and close the old buffer
    HardwareBufferPool.HardwareBufferWithFence result2 =
        pool.get(format2, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
    assertThat(result2.hardwareBuffer).isNotSameInstanceAs(buffer1);
    assertThat(buffer1.isClosed()).isTrue();

    result2.hardwareBuffer.close();
  }

  @Test
  public void get_differentDimensions_clearsIncompatibleBuffersFromFront() {
    HardwareBufferPool pool = new HardwareBufferPool(CAPACITY);
    Format format2 =
        new Format.Builder()
            .setWidth(200)
            .setHeight(200)
            .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
            .build();

    HardwareBufferPool.HardwareBufferWithFence result1 =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
    HardwareBufferPool.HardwareBufferWithFence result2 =
        pool.get(format2, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
    HardwareBuffer buffer1 = result1.hardwareBuffer;
    HardwareBuffer buffer2 = result2.hardwareBuffer;

    pool.recycle(buffer1, result1.acquireFence);
    pool.recycle(buffer2, result2.acquireFence);

    HardwareBufferPool.HardwareBufferWithFence resultFrame =
        pool.get(format2, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
    assertThat(resultFrame.hardwareBuffer).isSameInstanceAs(buffer2);
    assertThat(buffer1.isClosed()).isTrue();

    resultFrame.hardwareBuffer.close();
  }

  @Test
  public void get_differentColorInfo_clearsIncompatibleBuffersFromFront() {
    HardwareBufferPool pool = new HardwareBufferPool(CAPACITY);
    Format format2 =
        DEFAULT_FORMAT
            .buildUpon()
            .setColorInfo(
                new ColorInfo.Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorRange(C.COLOR_RANGE_LIMITED)
                    .setColorTransfer(C.COLOR_TRANSFER_HLG)
                    .build())
            .build();

    HardwareBufferPool.HardwareBufferWithFence result1 =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
    HardwareBufferPool.HardwareBufferWithFence result2 =
        pool.get(format2, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
    HardwareBuffer buffer1 = result1.hardwareBuffer;
    HardwareBuffer buffer2 = result2.hardwareBuffer;

    pool.recycle(buffer1, result1.acquireFence);
    pool.recycle(buffer2, result2.acquireFence);

    HardwareBufferPool.HardwareBufferWithFence resultFrame =
        pool.get(format2, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
    assertThat(resultFrame.hardwareBuffer).isSameInstanceAs(buffer2);
    assertThat(buffer1.isClosed()).isTrue();

    resultFrame.hardwareBuffer.close();
  }

  @Test
  public void get_atCapacity_returnsNull() {
    HardwareBufferPool pool = new HardwareBufferPool(CAPACITY);

    HardwareBufferPool.HardwareBufferWithFence[] results =
        new HardwareBufferPool.HardwareBufferWithFence[CAPACITY];
    for (int i = 0; i < CAPACITY; i++) {
      results[i] = pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
      assertThat(results[i]).isNotNull();
    }
    assertThat(pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {})).isNull();

    for (HardwareBufferPool.HardwareBufferWithFence result : results) {
      result.hardwareBuffer.close();
    }
  }

  @Test
  public void get_atCapacity_notifiesWakeupListenerOnReturn() {
    HardwareBufferPool pool = new HardwareBufferPool(CAPACITY);
    HardwareBufferPool.HardwareBufferWithFence[] results =
        new HardwareBufferPool.HardwareBufferWithFence[CAPACITY];
    for (int i = 0; i < CAPACITY; i++) {
      results[i] = pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
    }

    AtomicBoolean wakeupCalled = new AtomicBoolean(false);
    assertThat(
            pool.get(
                DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> wakeupCalled.set(true)))
        .isNull();
    assertThat(wakeupCalled.get()).isFalse();

    pool.recycle(results[0].hardwareBuffer, results[0].acquireFence);
    assertThat(wakeupCalled.get()).isTrue();

    pool.release();
    for (int i = 1; i < CAPACITY; i++) {
      results[i].hardwareBuffer.close();
    }
  }

  @Test
  public void recycle_onAlreadyRecycledBuffer_doesNotDecrementCapacityTwice() {
    HardwareBufferPool pool = new HardwareBufferPool(CAPACITY);
    HardwareBufferPool.HardwareBufferWithFence result =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});

    pool.recycle(result.hardwareBuffer, /* fence= */ null);
    pool.recycle(result.hardwareBuffer, /* fence= */ null);

    HardwareBufferPool.HardwareBufferWithFence[] results =
        new HardwareBufferPool.HardwareBufferWithFence[CAPACITY];
    for (int i = 0; i < CAPACITY; i++) {
      results[i] = pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
      assertThat(results[i]).isNotNull();
    }
    assertThat(pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {})).isNull();

    for (HardwareBufferPool.HardwareBufferWithFence r : results) {
      r.hardwareBuffer.close();
    }
  }

  @Test
  public void recycle_closedBuffer_throwsIllegalArgumentException() {
    HardwareBufferPool pool = new HardwareBufferPool(CAPACITY);
    HardwareBufferPool.HardwareBufferWithFence result =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});

    result.hardwareBuffer.close();

    assertThrows(
        IllegalArgumentException.class,
        () -> pool.recycle(result.hardwareBuffer, /* fence= */ null));
  }

  @Test
  public void release_closesAllPoolBuffers() {
    HardwareBufferPool pool = new HardwareBufferPool(CAPACITY);

    // Fill the pool with returned frames
    HardwareBufferPool.HardwareBufferWithFence result1 =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
    HardwareBuffer buffer1 = result1.hardwareBuffer;
    pool.recycle(buffer1, result1.acquireFence);

    HardwareBufferPool.HardwareBufferWithFence result2 =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
    HardwareBuffer buffer2 = result2.hardwareBuffer;
    pool.recycle(buffer2, result2.acquireFence);

    // Release the pool
    pool.release();

    assertThat(buffer1.isClosed()).isTrue();
    assertThat(buffer2.isClosed()).isTrue();
  }

  @Test
  public void recycle_afterRelease_closesBuffer() {
    HardwareBufferPool pool = new HardwareBufferPool(CAPACITY);
    HardwareBufferPool.HardwareBufferWithFence result =
        pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
    HardwareBuffer buffer = result.hardwareBuffer;

    pool.release();

    // Returning a frame after the pool is released should close its buffer
    pool.recycle(buffer, result.acquireFence);

    assertThat(buffer.isClosed()).isTrue();
  }

  @Test
  public void recycle_concurrentCalls_doNotCorruptPool()
      throws InterruptedException, ExecutionException, TimeoutException {
    try (ExecutorService testExecutor = Executors.newFixedThreadPool(4)) {
      HardwareBufferPool pool = new HardwareBufferPool(CAPACITY);
      HardwareBufferPool.HardwareBufferWithFence[] results =
          new HardwareBufferPool.HardwareBufferWithFence[CAPACITY];

      for (int j = 0; j < 100; j++) {
        for (int i = 0; i < CAPACITY; i++) {
          results[i] = pool.get(DEFAULT_FORMAT, DEFAULT_USAGE, /* wakeupListener= */ () -> {});
          assertThat(results[i]).isNotNull();
        }

        CountDownLatch returnLatch = new CountDownLatch(CAPACITY);
        for (HardwareBufferPool.HardwareBufferWithFence result : results) {
          testExecutor.execute(() -> {
            pool.recycle(result.hardwareBuffer, result.acquireFence);
            returnLatch.countDown();
          });
        }
        assertThat(returnLatch.await(TEST_TIMEOUT_MS, MILLISECONDS)).isTrue();
      }

      pool.release();
    }
  }

  private static SyncFenceWrapper createFence(long syncHandle, List<Long> destroyedSyncHandles) {
    HardwareBufferNativeHelpers helpers =
        new FakeHardwareBufferNativeHelpers() {
          @Override
          public void nativeDestroyEglSync(long displayHandle, long eglSyncHandle) {
            destroyedSyncHandles.add(eglSyncHandle);
          }
        };
    return SyncFenceWrapper.of(/* eglDisplayHandle= */ 1L, syncHandle, helpers);
  }
}
