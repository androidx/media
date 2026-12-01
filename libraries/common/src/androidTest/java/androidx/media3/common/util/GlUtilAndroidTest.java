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
package androidx.media3.common.util;

import static com.google.common.truth.Truth.assertThat;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeTrue;

import android.graphics.Bitmap;
import android.hardware.HardwareBuffer;
import android.opengl.EGL14;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import androidx.annotation.RequiresApi;
import androidx.media3.common.video.HardwareBufferNativeHelpers;
import androidx.media3.common.video.SyncFenceWrapper;
import androidx.media3.effect.HardwareBufferJni;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import com.google.common.collect.ImmutableList;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Instrumentation tests for {@link GlUtil}. */
@RunWith(AndroidJUnit4.class)
public final class GlUtilAndroidTest {

  // Sentinel handle only for tests where GlUtil.awaitEglSync returns before invoking JNI;
  // must never be forwarded to native EGL.
  private static final long FAKE_EGL_SYNC_HANDLE = 1L;

  private EGLDisplay eglDisplay;
  private EGLContext eglContext;
  private EGLSurface placeholderSurface;

  @Before
  public void setUp() throws Exception {
    eglDisplay = GlUtil.getDefaultEglDisplay();
    eglContext = GlUtil.createEglContext(eglDisplay);
    placeholderSurface = GlUtil.createFocusedPlaceholderEglSurface(eglContext, eglDisplay);
  }

  @After
  public void tearDown() throws Exception {
    GlUtil.destroyEglSurface(eglDisplay, placeholderSurface);
    GlUtil.destroyEglContext(eglDisplay, eglContext);
  }

  @Test
  public void createSyncFences_nonPositiveCount_throwsIllegalArgumentException() throws Exception {
    assertThrows(
        IllegalArgumentException.class,
        () -> GlUtil.createSyncFences(/* count= */ 0, HardwareBufferJni.INSTANCE));
    assertThrows(
        IllegalArgumentException.class,
        () -> GlUtil.createSyncFences(/* count= */ -1, HardwareBufferJni.INSTANCE));
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  public void createSyncFences_onApi33OrHigher_returnsFencesIfSupported() throws Exception {
    String extensions = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS);
    assumeTrue(extensions != null && extensions.contains("EGL_ANDROID_native_fence_sync"));

    ImmutableList<SyncFenceWrapper> syncFences =
        GlUtil.createSyncFences(/* count= */ 2, HardwareBufferJni.INSTANCE);

    try {
      assertThat(syncFences).hasSize(2);
      for (SyncFenceWrapper syncFence : syncFences) {
        assertThat(syncFence.asSyncFence().isValid()).isTrue();
      }
    } finally {
      for (SyncFenceWrapper syncFence : syncFences) {
        syncFence.close();
      }
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 29, maxSdkVersion = 32)
  public void createSyncFences_belowApi33_returnsFencesIfSupported() throws Exception {
    String extensions = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS);
    assumeTrue(extensions != null && extensions.contains("EGL_KHR_fence_sync"));

    ImmutableList<SyncFenceWrapper> syncFences =
        GlUtil.createSyncFences(/* count= */ 2, HardwareBufferJni.INSTANCE);

    try {
      assertThat(syncFences).hasSize(2);
      for (SyncFenceWrapper syncFence : syncFences) {
        assertThat(syncFence.awaitMs(/* timeoutMs= */ 500)).isTrue();
      }
    } finally {
      for (SyncFenceWrapper syncFence : syncFences) {
        syncFence.close();
      }
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 29, maxSdkVersion = 32)
  public void createSyncFences_belowApi33PartialCreationFailure_closesCreatedFences()
      throws Exception {
    String extensions = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS);
    assumeTrue(extensions != null && extensions.contains("EGL_KHR_fence_sync"));
    long[] createdSyncHandle = new long[1];
    List<Long> destroyedSyncHandles = new ArrayList<>();
    HardwareBufferNativeHelpers nativeHelpers =
        new ForwardingHardwareBufferNativeHelpers() {
          private boolean firstCall = true;

          @Override
          public long nativeCreateEglSyncFence(long displayHandle) {
            // Create the first fence normally, then return 0 to force failure on the second fence.
            if (firstCall) {
              firstCall = false;
              createdSyncHandle[0] = super.nativeCreateEglSyncFence(displayHandle);
              return createdSyncHandle[0];
            }
            return 0L;
          }

          @Override
          public void nativeDestroyEglSync(long displayHandle, long eglSyncHandle) {
            destroyedSyncHandles.add(eglSyncHandle);
            super.nativeDestroyEglSync(displayHandle, eglSyncHandle);
          }
        };

    ImmutableList<SyncFenceWrapper> syncFences =
        GlUtil.createSyncFences(/* count= */ 2, nativeHelpers);

    assertThat(createdSyncHandle[0]).isNotEqualTo(0L);
    assertThat(syncFences).isEmpty();
    assertThat(destroyedSyncHandles).containsExactly(createdSyncHandle[0]);
  }

  @Test
  public void awaitEglSync_matchingCurrentDisplay_callsNativeWaitEglSync() throws Exception {
    String extensions = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS);
    assumeTrue(extensions != null && extensions.contains("EGL_KHR_wait_sync"));
    AtomicBoolean waitCalled = new AtomicBoolean();
    HardwareBufferNativeHelpers trackingHelpers =
        new ForwardingHardwareBufferNativeHelpers() {
          @Override
          public boolean nativeWaitEglSync(long displayHandle, long eglSyncHandle) {
            waitCalled.set(true);
            return super.nativeWaitEglSync(displayHandle, eglSyncHandle);
          }
        };
    long displayHandle = eglDisplay.getNativeHandle();
    long eglSyncHandle = HardwareBufferJni.INSTANCE.nativeCreateEglSyncFence(displayHandle);
    assertThat(eglSyncHandle).isNotEqualTo(0L);
    try {
      // Flush the fence command into the GPU queue before waiting on it.
      GLES20.glFlush();
      GlUtil.checkGlError();

      assertThat(GlUtil.awaitEglSync(displayHandle, eglSyncHandle, trackingHelpers)).isTrue();
      assertThat(waitCalled.get()).isTrue();
    } finally {
      HardwareBufferJni.INSTANCE.nativeDestroyEglSync(displayHandle, eglSyncHandle);
    }
  }

  @Test
  public void awaitEglSync_mismatchedDisplayHandle_returnsFalseWithoutCallingNativeWait() {
    AtomicBoolean waitCalled = new AtomicBoolean();
    HardwareBufferNativeHelpers trackingHelpers =
        new ForwardingHardwareBufferNativeHelpers() {
          @Override
          public boolean nativeWaitEglSync(long displayHandle, long eglSyncHandle) {
            waitCalled.set(true);
            // Never forward FAKE_EGL_SYNC_HANDLE or a mismatched display handle to native EGL.
            return false;
          }
        };
    long mismatchedDisplayHandle = eglDisplay.getNativeHandle() + 1L;

    assertThat(GlUtil.awaitEglSync(mismatchedDisplayHandle, FAKE_EGL_SYNC_HANDLE, trackingHelpers))
        .isFalse();
    assertThat(waitCalled.get()).isFalse();
  }

  @Test
  public void awaitEglSync_withoutCurrentContext_returnsFalseWithoutCallingNativeWait()
      throws Exception {
    AtomicBoolean waitCalled = new AtomicBoolean();
    HardwareBufferNativeHelpers trackingHelpers =
        new ForwardingHardwareBufferNativeHelpers() {
          @Override
          public boolean nativeWaitEglSync(long displayHandle, long eglSyncHandle) {
            waitCalled.set(true);
            // Never forward FAKE_EGL_SYNC_HANDLE to native EGL.
            return false;
          }
        };
    EGL14.eglMakeCurrent(
        eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
    GlUtil.checkEglException("Error clearing current context");

    assertThat(
            GlUtil.awaitEglSync(
                eglDisplay.getNativeHandle(), FAKE_EGL_SYNC_HANDLE, trackingHelpers))
        .isFalse();
    assertThat(waitCalled.get()).isFalse();
  }

  @Test
  @SdkSuppress(minSdkVersion = 29, maxSdkVersion = 32)
  public void awaitEglSyncOrCpuMs_whenNativeWaitReturnsFalse_fallsBackToClientWait()
      throws Exception {
    String extensions = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS);
    assumeTrue(extensions != null && extensions.contains("EGL_KHR_fence_sync"));
    AtomicBoolean gpuWaitCalled = new AtomicBoolean();
    AtomicBoolean clientWaitCalled = new AtomicBoolean();
    HardwareBufferNativeHelpers trackingHelpers =
        new ForwardingHardwareBufferNativeHelpers() {
          @Override
          public boolean nativeWaitEglSync(long displayHandle, long eglSyncHandle) {
            gpuWaitCalled.set(true);
            return false;
          }

          @Override
          public boolean nativeClientWaitEglSync(
              long displayHandle, long eglSyncHandle, long timeoutNs) {
            clientWaitCalled.set(true);
            return super.nativeClientWaitEglSync(displayHandle, eglSyncHandle, timeoutNs);
          }
        };
    ImmutableList<SyncFenceWrapper> syncFences =
        GlUtil.createSyncFences(/* count= */ 1, trackingHelpers);
    assertThat(syncFences).hasSize(1);
    SyncFenceWrapper syncFence = syncFences.get(0);
    try {
      assertThat(syncFence.awaitEglSyncOrCpuMs(/* timeoutMs= */ 500)).isTrue();
      if (extensions.contains("EGL_KHR_wait_sync")) {
        assertThat(gpuWaitCalled.get()).isTrue();
      }
      assertThat(clientWaitCalled.get()).isTrue();
    } finally {
      syncFence.close();
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 29, maxSdkVersion = 32)
  public void awaitEglSyncOrCpuMs_onThreadWithoutEglContext_fallsBackToClientWait()
      throws Exception {
    String extensions = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS);
    assumeTrue(extensions != null && extensions.contains("EGL_KHR_fence_sync"));
    AtomicBoolean gpuWaitCalled = new AtomicBoolean();
    AtomicBoolean clientWaitCalled = new AtomicBoolean();
    HardwareBufferNativeHelpers trackingHelpers =
        new ForwardingHardwareBufferNativeHelpers() {
          @Override
          public boolean nativeWaitEglSync(long displayHandle, long eglSyncHandle) {
            gpuWaitCalled.set(true);
            return false;
          }

          @Override
          public boolean nativeClientWaitEglSync(
              long displayHandle, long eglSyncHandle, long timeoutNs) {
            clientWaitCalled.set(true);
            return super.nativeClientWaitEglSync(displayHandle, eglSyncHandle, timeoutNs);
          }
        };
    ImmutableList<SyncFenceWrapper> syncFences =
        GlUtil.createSyncFences(/* count= */ 1, trackingHelpers);
    assertThat(syncFences).hasSize(1);
    SyncFenceWrapper syncFence = syncFences.get(0);
    ExecutorService backgroundExecutor = Executors.newSingleThreadExecutor();
    try {
      Future<Boolean> signaled =
          backgroundExecutor.submit(() -> {
            assertThat(EGL14.eglGetCurrentContext()).isEqualTo(EGL14.EGL_NO_CONTEXT);
            boolean result = syncFence.awaitEglSyncOrCpuMs(/* timeoutMs= */ 500);
            syncFence.close();
            return result;
          });
      assertThat(signaled.get(/* timeout= */ 5, SECONDS)).isTrue();
      assertThat(gpuWaitCalled.get()).isFalse();
      assertThat(clientWaitCalled.get()).isTrue();
    } finally {
      backgroundExecutor.shutdownNow();
      backgroundExecutor.awaitTermination(/* timeout= */ 5, SECONDS);
      syncFence.close();
    }
  }

  private static class ForwardingHardwareBufferNativeHelpers
      implements HardwareBufferNativeHelpers {

    @RequiresApi(26)
    @Override
    public boolean nativeCopyBitmapToHardwareBuffer(Bitmap bitmap, HardwareBuffer hb) {
      return HardwareBufferJni.INSTANCE.nativeCopyBitmapToHardwareBuffer(bitmap, hb);
    }

    @RequiresApi(26)
    @Override
    public boolean nativeCopyHardwareBufferToHardwareBuffer(
        HardwareBuffer srcHb, HardwareBuffer dstHb) {
      return HardwareBufferJni.INSTANCE.nativeCopyHardwareBufferToHardwareBuffer(srcHb, dstHb);
    }

    @Override
    public long nativeCreateEglSyncFence(long displayHandle) {
      return HardwareBufferJni.INSTANCE.nativeCreateEglSyncFence(displayHandle);
    }

    @Override
    public boolean nativeClientWaitEglSync(long displayHandle, long eglSyncHandle, long timeoutNs) {
      return HardwareBufferJni.INSTANCE.nativeClientWaitEglSync(
          displayHandle, eglSyncHandle, timeoutNs);
    }

    @Override
    public boolean nativeWaitEglSync(long displayHandle, long eglSyncHandle) {
      return HardwareBufferJni.INSTANCE.nativeWaitEglSync(displayHandle, eglSyncHandle);
    }

    @Override
    public void nativeDestroyEglSync(long displayHandle, long eglSyncHandle) {
      HardwareBufferJni.INSTANCE.nativeDestroyEglSync(displayHandle, eglSyncHandle);
    }
  }
}
