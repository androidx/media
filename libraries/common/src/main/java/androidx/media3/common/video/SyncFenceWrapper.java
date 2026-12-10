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
import static com.google.common.base.Preconditions.checkState;
import static java.util.concurrent.TimeUnit.MILLISECONDS;

import android.hardware.SyncFence;
import android.opengl.EGL14;
import android.opengl.EGL15;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSync;
import androidx.annotation.RequiresApi;
import androidx.annotation.RestrictTo;
import androidx.media3.common.util.ExperimentalApi;
import androidx.media3.common.util.GlUtil;
import com.google.common.collect.ImmutableList;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;

/**
 * A wrapper for {@link SyncFence} or an EGL-backed fence ({@link EGLSync} on API 33+ or {@code
 * EGLSyncKHR} below API 33) that exists on all API levels.
 *
 * <p>Operations ({@link #asSyncFence}, {@link #await}, {@link #awaitMs}, {@link #awaitForever},
 * {@link #awaitEglSyncOrCpuMs}) and {@link #close()} must not be called concurrently from different
 * threads.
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
    return new EglSyncKhrImpl(eglDisplayHandle, eglSyncHandle, nativeHelpers);
  }

  /**
   * Returns {@code count} {@link SyncFenceWrapper} instances sharing ownership of {@code eglSync}.
   *
   * <p>The {@code eglSync} must have been created with {@link EGLExt#EGL_SYNC_NATIVE_FENCE_ANDROID}
   * on {@code eglDisplay} and flushed into the GL command stream. The underlying {@link EGLSync} is
   * destroyed once all {@code count} wrappers have been {@linkplain #close() closed}.
   *
   * @param eglDisplay The {@link EGLDisplay} that owns {@code eglSync}.
   * @param eglSync The {@link EGLSync} to share ownership of.
   * @param count The number of wrappers to create.
   */
  @RequiresApi(33)
  @RestrictTo(LIBRARY_GROUP)
  public static ImmutableList<SyncFenceWrapper> of(
      EGLDisplay eglDisplay, EGLSync eglSync, int count) {
    checkArgument(count > 0);
    checkArgument(
        !Objects.equals(eglDisplay, EGL14.EGL_NO_DISPLAY)
            && !Objects.equals(eglSync, EGL15.EGL_NO_SYNC));
    AtomicInteger remainingReferences = new AtomicInteger(count);
    ImmutableList.Builder<SyncFenceWrapper> wrappers = ImmutableList.builderWithExpectedSize(count);
    for (int i = 0; i < count; i++) {
      wrappers.add(new EglNativeFenceImpl(eglDisplay, eglSync, remainingReferences));
    }
    return wrappers.build();
  }

  /**
   * Returns a {@link SyncFence} representing this fence.
   *
   * <p>The returned {@link SyncFence} is owned by this wrapper and will be closed when {@link
   * #close()} is called.
   *
   * @throws IllegalStateException if called below API 33, if not backed by a native sync fence, if
   *     called after {@link #close()} on an EGL-backed fence ({@link EGLSync} or {@code
   *     EGLSyncKHR}), or if native fence extraction fails.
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
   * Inserts a GPU-side wait for the fence into the current OpenGL context without blocking the CPU,
   * falling back to {@link #awaitMs(long)} if GPU-side waiting is unavailable.
   *
   * <p>GPU-side waiting requires an {@code EGLSyncKHR}-backed fence, a current {@code EGLContext}
   * bound to the same {@code EGLDisplay} that created the fence, and {@code EGL_KHR_wait_sync}
   * support. API 33+ {@link SyncFence} and {@link EGLSync}-backed instances fall back to {@link
   * #awaitMs(long)}.
   *
   * <p>Callers that read or write the associated buffer on the CPU (for example, CPU-copying
   * consumers) must use {@link #awaitMs(long)} instead, even when called on a GL thread.
   *
   * @param timeoutMs The fallback CPU wait timeout in milliseconds if GPU-side waiting is
   *     unavailable. If negative, waits forever.
   * @return {@code true} if the fence is already closed, the GPU-side wait was enqueued, or the
   *     fallback CPU wait signaled before {@code timeoutMs}.
   */
  @RestrictTo(LIBRARY_GROUP)
  public boolean awaitEglSyncOrCpuMs(long timeoutMs) {
    return awaitMs(timeoutMs);
  }

  /**
   * Closes the fence and releases its underlying resources.
   *
   * <p>Every wrapper must be closed even after {@link #asSyncFence()} has been called (and even if
   * the returned {@link SyncFence} was passed to an API such as {@code Image.setFence} that
   * duplicates its own fd). Closing releases both any {@link SyncFence} owned by this wrapper and
   * this wrapper's reference to any underlying EGL-backed fence ({@link EGLSync} on API 33+ or
   * {@code EGLSyncKHR} below API 33).
   *
   * <p>Must not be called concurrently with {@link #asSyncFence}, {@link #await}, {@link #awaitMs},
   * {@link #awaitForever}, or {@link #awaitEglSyncOrCpuMs}.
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

  /**
   * API 33+ {@link SyncFenceWrapper} backed by an EGL 1.5 {@link EGLSync} created with {@link
   * EGLExt#EGL_SYNC_NATIVE_FENCE_ANDROID}.
   *
   * <p>Lazily extracts and caches a native {@link SyncFence} via {@link
   * EGLExt#eglDupNativeFenceFDANDROID} on {@link #asSyncFence()}. Because {@link #of(EGLDisplay,
   * EGLSync, int)} shares one {@link EGLSync} across {@code count} wrappers, every wrapper must
   * call {@link #close()} to close its cached {@link SyncFence} (if extracted) and decrement the
   * shared reference count so {@link EGL15#eglDestroySync} runs once all wrappers have closed.
   *
   * <p>Uses {@link EGLSync} (an EGL 1.5 construct required by {@link
   * EGLExt#eglDupNativeFenceFDANDROID}) rather than {@link EglSyncKhrImpl}'s JNI {@code EGLSyncKHR}
   * path used below API 33.
   */
  @RequiresApi(33)
  private static final class EglNativeFenceImpl extends SyncFenceWrapper {

    private final EGLDisplay eglDisplay;
    private final EGLSync eglSync;
    private final AtomicInteger remainingReferences;
    private final AtomicBoolean isClosed;
    private @Nullable SyncFence syncFence;

    private EglNativeFenceImpl(
        EGLDisplay eglDisplay, EGLSync eglSync, AtomicInteger remainingReferences) {
      this.eglDisplay = eglDisplay;
      this.eglSync = eglSync;
      this.remainingReferences = remainingReferences;
      this.isClosed = new AtomicBoolean();
    }

    @Override
    public SyncFence asSyncFence() {
      checkState(!isClosed.get());
      if (syncFence != null) {
        return syncFence;
      }
      SyncFence nativeFence = EGLExt.eglDupNativeFenceFDANDROID(eglDisplay, eglSync);
      if (!nativeFence.isValid()) {
        int eglError = EGL14.eglGetError();
        nativeFence.close();
        throw new IllegalStateException(
            "eglDupNativeFenceFDANDROID produced an invalid SyncFence: 0x"
                + Integer.toHexString(eglError));
      }
      syncFence = nativeFence;
      return nativeFence;
    }

    @Override
    public boolean await(Duration timeout) {
      return awaitEglSync(timeout.isNegative() ? EGL15.EGL_FOREVER : timeout.toNanos());
    }

    @Override
    public boolean awaitMs(long timeoutMs) {
      return awaitEglSync(timeoutMs < 0 ? EGL15.EGL_FOREVER : MILLISECONDS.toNanos(timeoutMs));
    }

    @Override
    public void awaitForever() {
      boolean unused = awaitEglSync(/* timeoutNs= */ EGL15.EGL_FOREVER);
    }

    @Override
    public void close() {
      if (!isClosed.compareAndSet(false, true)) {
        return;
      }
      @Nullable SyncFence extractedFence = syncFence;
      syncFence = null;
      if (extractedFence != null) {
        extractedFence.close();
      }
      if (remainingReferences.decrementAndGet() == 0) {
        if (!EGL15.eglDestroySync(eglDisplay, eglSync)) {
          int unusedError = EGL14.eglGetError();
        }
      }
    }

    private boolean awaitEglSync(long timeoutNs) {
      if (isClosed.get()) {
        return true;
      }
      int status = EGL15.eglClientWaitSync(eglDisplay, eglSync, /* flags= */ 0, timeoutNs);
      if (status != EGL15.EGL_CONDITION_SATISFIED && status != EGL15.EGL_TIMEOUT_EXPIRED) {
        int unusedError = EGL14.eglGetError();
      }
      return status == EGL15.EGL_CONDITION_SATISFIED;
    }
  }

  private static final class EglSyncKhrImpl extends SyncFenceWrapper {

    private final long eglDisplayHandle;
    private final long eglSyncHandle;
    private final HardwareBufferNativeHelpers nativeHelpers;
    private final AtomicBoolean isClosed;

    private EglSyncKhrImpl(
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
    public boolean awaitEglSyncOrCpuMs(long timeoutMs) {
      if (isClosed.get()) {
        return true;
      }
      if (GlUtil.awaitEglSync(eglDisplayHandle, eglSyncHandle, nativeHelpers)) {
        return true;
      }
      return awaitMs(timeoutMs);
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
