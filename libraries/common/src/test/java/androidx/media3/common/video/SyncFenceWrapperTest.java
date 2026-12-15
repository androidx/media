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
import static org.junit.Assert.assertThrows;

import android.opengl.EGL14;
import android.opengl.EGL15;
import android.opengl.EGLDisplay;
import android.opengl.EGLSync;
import androidx.media3.test.utils.FakeHardwareBufferNativeHelpers;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/** Unit tests for {@link SyncFenceWrapper}. */
@RunWith(AndroidJUnit4.class)
@Config(minSdk = 26)
public final class SyncFenceWrapperTest {

  private static final long EGL_DISPLAY_HANDLE = 7L;
  private static final long EGL_SYNC_HANDLE = 42L;

  @Test
  public void of_zeroHandle_throwsIllegalArgumentException() {
    FakeHardwareBufferNativeHelpers helpers = new FakeHardwareBufferNativeHelpers();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            SyncFenceWrapper.of(
                /* eglDisplayHandle= */ 0L, /* eglSyncHandle= */ EGL_SYNC_HANDLE, helpers));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            SyncFenceWrapper.of(
                /* eglDisplayHandle= */ EGL_DISPLAY_HANDLE, /* eglSyncHandle= */ 0L, helpers));
  }

  @Test
  public void awaitAndClose_nativeEglSync_delegatesHandlesAndTimeouts() {
    List<Long> waitDisplayHandles = new ArrayList<>();
    List<Long> waitSyncHandles = new ArrayList<>();
    List<Long> waitTimeoutsNs = new ArrayList<>();
    List<Long> destroyedDisplayHandles = new ArrayList<>();
    List<Long> destroyedSyncHandles = new ArrayList<>();
    HardwareBufferNativeHelpers helpers =
        new FakeHardwareBufferNativeHelpers() {
          @Override
          public boolean nativeClientWaitEglSync(
              long displayHandle, long eglSyncHandle, long timeoutNs) {
            waitDisplayHandles.add(displayHandle);
            waitSyncHandles.add(eglSyncHandle);
            waitTimeoutsNs.add(timeoutNs);
            return true;
          }

          @Override
          public void nativeDestroyEglSync(long displayHandle, long eglSyncHandle) {
            destroyedDisplayHandles.add(displayHandle);
            destroyedSyncHandles.add(eglSyncHandle);
          }
        };
    SyncFenceWrapper wrapper = SyncFenceWrapper.of(EGL_DISPLAY_HANDLE, EGL_SYNC_HANDLE, helpers);

    assertThat(wrapper.awaitMs(/* timeoutMs= */ 500)).isTrue();
    assertThat(wrapper.awaitMs(/* timeoutMs= */ 0)).isTrue();
    assertThat(wrapper.awaitMs(/* timeoutMs= */ -5)).isTrue();
    assertThat(wrapper.await(Duration.ofMillis(250))).isTrue();
    assertThat(wrapper.await(Duration.ZERO)).isTrue();
    assertThat(wrapper.await(Duration.ofMillis(-1))).isTrue();
    wrapper.awaitForever();
    wrapper.close();

    assertThat(waitDisplayHandles)
        .containsExactly(
            EGL_DISPLAY_HANDLE,
            EGL_DISPLAY_HANDLE,
            EGL_DISPLAY_HANDLE,
            EGL_DISPLAY_HANDLE,
            EGL_DISPLAY_HANDLE,
            EGL_DISPLAY_HANDLE,
            EGL_DISPLAY_HANDLE);
    assertThat(waitSyncHandles)
        .containsExactly(
            EGL_SYNC_HANDLE,
            EGL_SYNC_HANDLE,
            EGL_SYNC_HANDLE,
            EGL_SYNC_HANDLE,
            EGL_SYNC_HANDLE,
            EGL_SYNC_HANDLE,
            EGL_SYNC_HANDLE);
    assertThat(waitTimeoutsNs)
        .containsExactly(500_000_000L, 0L, -1L, 250_000_000L, 0L, -1L, -1L)
        .inOrder();
    assertThat(destroyedDisplayHandles).containsExactly(EGL_DISPLAY_HANDLE);
    assertThat(destroyedSyncHandles).containsExactly(EGL_SYNC_HANDLE);
  }

  @Test
  public void await_nativeClientWaitReturnsFalse_returnsFalse() {
    FakeHardwareBufferNativeHelpers helpers = new FakeHardwareBufferNativeHelpers();
    helpers.shouldSucceed = false;
    SyncFenceWrapper wrapper = SyncFenceWrapper.of(EGL_DISPLAY_HANDLE, EGL_SYNC_HANDLE, helpers);

    assertThat(wrapper.awaitMs(/* timeoutMs= */ 100)).isFalse();
    assertThat(wrapper.await(Duration.ofMillis(100))).isFalse();
  }

  @Test
  @Config(minSdk = 33)
  public void asSyncFence_nativeEglSync_throwsIllegalStateException() {
    SyncFenceWrapper wrapper =
        SyncFenceWrapper.of(
            EGL_DISPLAY_HANDLE, EGL_SYNC_HANDLE, new FakeHardwareBufferNativeHelpers());

    assertThrows(IllegalStateException.class, wrapper::asSyncFence);
  }

  @Test
  public void close_calledMultipleTimes_destroysOnceAndSkipsSubsequentWait() {
    List<Long> waitCalls = new ArrayList<>();
    List<Long> destroyedHandles = new ArrayList<>();
    HardwareBufferNativeHelpers helpers =
        new FakeHardwareBufferNativeHelpers() {
          @Override
          public boolean nativeClientWaitEglSync(
              long displayHandle, long eglSyncHandle, long timeoutNs) {
            waitCalls.add(timeoutNs);
            return true;
          }

          @Override
          public void nativeDestroyEglSync(long displayHandle, long eglSyncHandle) {
            destroyedHandles.add(eglSyncHandle);
          }
        };
    SyncFenceWrapper wrapper = SyncFenceWrapper.of(EGL_DISPLAY_HANDLE, EGL_SYNC_HANDLE, helpers);

    wrapper.close();
    wrapper.close();
    assertThat(wrapper.awaitMs(/* timeoutMs= */ 100)).isTrue();
    assertThat(wrapper.await(Duration.ofMillis(100))).isTrue();
    assertThat(wrapper.awaitEglSyncOrCpuMs(/* timeoutMs= */ 100)).isTrue();
    wrapper.awaitForever();

    assertThat(destroyedHandles).containsExactly(EGL_SYNC_HANDLE);
    assertThat(waitCalls).isEmpty();
  }

  @Test
  public void awaitEglSyncOrCpuMs_withoutCurrentEglContext_fallsBackToAwaitMs() {
    List<Long> waitTimeoutsNs = new ArrayList<>();
    HardwareBufferNativeHelpers helpers =
        new FakeHardwareBufferNativeHelpers() {
          @Override
          public boolean nativeClientWaitEglSync(
              long displayHandle, long eglSyncHandle, long timeoutNs) {
            waitTimeoutsNs.add(timeoutNs);
            return false;
          }
        };
    SyncFenceWrapper wrapper = SyncFenceWrapper.of(EGL_DISPLAY_HANDLE, EGL_SYNC_HANDLE, helpers);

    assertThat(wrapper.awaitEglSyncOrCpuMs(/* timeoutMs= */ 100)).isFalse();
    assertThat(waitTimeoutsNs).containsExactly(100_000_000L);
  }

  @Test
  @Config(minSdk = 33)
  public void of_eglSyncNonPositiveCount_throwsIllegalArgumentException() {
    EGLDisplay validDisplay = createRobolectricEglDisplay(EGL_DISPLAY_HANDLE);
    EGLSync validSync = createRobolectricEglSync(EGL_SYNC_HANDLE);

    assertThrows(
        IllegalArgumentException.class,
        () -> SyncFenceWrapper.of(validDisplay, validSync, /* count= */ 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> SyncFenceWrapper.of(validDisplay, validSync, /* count= */ -1));
  }

  @Test
  @Config(minSdk = 33)
  public void of_eglSyncInvalidHandle_throwsIllegalArgumentException() {
    EGLDisplay originalNoDisplay = EGL14.EGL_NO_DISPLAY;
    EGLSync originalNoSync = EGL15.EGL_NO_SYNC;
    EGLDisplay noDisplay = createRobolectricEglDisplay(/* handle= */ 0L);
    EGLSync noSync = createRobolectricEglSync(/* handle= */ 0L);
    EGLDisplay validDisplay = createRobolectricEglDisplay(EGL_DISPLAY_HANDLE);
    EGLSync validSync = createRobolectricEglSync(EGL_SYNC_HANDLE);
    try {
      // Robolectric skips EGL14/EGL15 native static initialization, leaving these constants null.
      ReflectionHelpers.setStaticField(EGL14.class, "EGL_NO_DISPLAY", noDisplay);
      ReflectionHelpers.setStaticField(EGL15.class, "EGL_NO_SYNC", noSync);

      assertThrows(
          IllegalArgumentException.class,
          () -> SyncFenceWrapper.of(noDisplay, validSync, /* count= */ 1));
      assertThrows(
          IllegalArgumentException.class,
          () -> SyncFenceWrapper.of(validDisplay, noSync, /* count= */ 1));
    } finally {
      ReflectionHelpers.setStaticField(EGL14.class, "EGL_NO_DISPLAY", originalNoDisplay);
      ReflectionHelpers.setStaticField(EGL15.class, "EGL_NO_SYNC", originalNoSync);
    }
  }

  private static EGLDisplay createRobolectricEglDisplay(long handle) {
    // EGLDisplay has a package-private constructor and Robolectric skips EGL14 native static
    // initialization, so construct test handles via reflection.
    return ReflectionHelpers.callConstructor(
        EGLDisplay.class, ClassParameter.from(long.class, handle));
  }

  private static EGLSync createRobolectricEglSync(long handle) {
    // EGLSync has a package-private constructor and no Robolectric shadow, so construct test
    // handles via reflection.
    return ReflectionHelpers.callConstructor(
        EGLSync.class, ClassParameter.from(long.class, handle));
  }
}
