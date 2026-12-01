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

import static androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP;
import static com.google.common.base.Preconditions.checkArgument;
import static java.util.concurrent.TimeUnit.MILLISECONDS;

import android.hardware.SyncFence;
import androidx.annotation.RequiresApi;
import androidx.annotation.RestrictTo;
import androidx.media3.common.util.ExperimentalApi;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A wrapper for {@link SyncFence} or a native {@code EGLSyncKHR} that exists on all API levels.
 *
 * <p>Wait methods ({@link #await}, {@link #awaitMs}, {@link #awaitForever}) and {@link #close()}
 * must not be called concurrently from different threads.
 */
@ExperimentalApi // TODO: b/498176910 Remove once SyncFenceWrapper is production ready.
public abstract class SyncFenceWrapper {

  private SyncFenceWrapper() {}

  /** Returns a {@link SyncFenceWrapper} that wraps the given {@code syncFence}. */
  @RequiresApi(33)
  public static SyncFenceWrapper of(SyncFence syncFence) {
    return new NativeFenceImpl(syncFence);
  }

  /**
   * Returns a {@link SyncFenceWrapper} taking ownership of the native {@code EGLSyncKHR} handle.
   *
   * <p>The returned wrapper owns {@code eglSyncHandle} and destroys it via {@link
   * HardwareBufferNativeHelpers#nativeDestroyEglSync} when {@link #close()} is called.
   *
   * @param eglDisplayHandle The native {@code EGLDisplay} handle that owns {@code eglSyncHandle}.
   * @param eglSyncHandle The native {@code EGLSyncKHR} handle to take ownership of.
   * @param nativeHelpers The {@link HardwareBufferNativeHelpers} used to wait on and destroy the
   *     handle.
   */
  @RestrictTo(LIBRARY_GROUP)
  public static SyncFenceWrapper of(
      long eglDisplayHandle, long eglSyncHandle, HardwareBufferNativeHelpers nativeHelpers) {
    checkArgument(eglDisplayHandle != 0 && eglSyncHandle != 0);
    return new EglSyncImpl(eglDisplayHandle, eglSyncHandle, nativeHelpers);
  }

  /**
   * Returns the wrapped {@link SyncFence}.
   *
   * @throws IllegalStateException if called on API level &lt; 33 or not backed by a {@link
   *     SyncFence}.
   */
  @RequiresApi(33)
  public abstract SyncFence asSyncFence();

  /**
   * Waits for the fence to signal.
   *
   * <p>If {@code timeout} is negative, waits forever.
   */
  @RequiresApi(26)
  public abstract boolean await(Duration timeout);

  /**
   * Waits for the fence to signal.
   *
   * <p>If {@code timeoutMs} is negative, waits forever.
   */
  public abstract boolean awaitMs(long timeoutMs);

  /** Waits forever for the fence to signal. */
  public abstract void awaitForever();

  /**
   * Closes the fence.
   *
   * <p>Must not be called concurrently with {@link #await}, {@link #awaitMs}, or {@link
   * #awaitForever}.
   */
  public abstract void close();

  @RequiresApi(33)
  private static final class NativeFenceImpl extends SyncFenceWrapper {

    private final SyncFence syncFence;

    private NativeFenceImpl(SyncFence syncFence) {
      this.syncFence = syncFence;
    }

    @Override
    public SyncFence asSyncFence() {
      return syncFence;
    }

    @Override
    public boolean await(Duration timeout) {
      return syncFence.await(timeout);
    }

    @Override
    public boolean awaitMs(long timeoutMs) {
      return syncFence.await(Duration.ofMillis(timeoutMs));
    }

    @Override
    public void awaitForever() {
      syncFence.awaitForever();
    }

    @Override
    public void close() {
      syncFence.close();
    }
  }

  private static final class EglSyncImpl extends SyncFenceWrapper {

    private final long eglDisplayHandle;
    private final long eglSyncHandle;
    private final HardwareBufferNativeHelpers nativeHelpers;
    private final AtomicBoolean isClosed;

    private EglSyncImpl(
        long eglDisplayHandle, long eglSyncHandle, HardwareBufferNativeHelpers nativeHelpers) {
      this.eglDisplayHandle = eglDisplayHandle;
      this.eglSyncHandle = eglSyncHandle;
      this.nativeHelpers = nativeHelpers;
      this.isClosed = new AtomicBoolean();
    }

    @RequiresApi(33)
    @Override
    public SyncFence asSyncFence() {
      throw new IllegalStateException();
    }

    @RequiresApi(26)
    @Override
    public boolean await(Duration timeout) {
      return awaitNativeEglSync(timeout.isNegative() ? -1L : timeout.toNanos());
    }

    @Override
    public boolean awaitMs(long timeoutMs) {
      return awaitNativeEglSync(timeoutMs < 0 ? -1L : MILLISECONDS.toNanos(timeoutMs));
    }

    @Override
    public void awaitForever() {
      boolean unused = awaitNativeEglSync(/* timeoutNs= */ -1L);
    }

    @Override
    public void close() {
      if (isClosed.compareAndSet(false, true)) {
        nativeHelpers.nativeDestroyEglSync(eglDisplayHandle, eglSyncHandle);
      }
    }

    private boolean awaitNativeEglSync(long timeoutNs) {
      return isClosed.get()
          || nativeHelpers.nativeClientWaitEglSync(eglDisplayHandle, eglSyncHandle, timeoutNs);
    }
  }
}
