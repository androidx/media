/*
 * Copyright (C) 2019 The Android Open Source Project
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

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Looper;
import android.os.PowerManager;
import android.os.PowerManager.WakeLock;
import java.util.concurrent.atomic.AtomicBoolean;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;

/**
 * Utility class to handle a {@link WakeLock}.
 *
 * <p>The handling of wake locks requires the {@link android.Manifest.permission#WAKE_LOCK}
 * permission.
 *
 * <p>The constructor may be called on any thread, provided there is a happens-before relationship
 * between construction and any subsequent use of this class. All other methods must be called from
 * a single thread. This can be the main thread as all blocking operations are internally handled on
 * the background {@link Looper} thread provided in the constructor.
 */
@UnstableApi
public final class WakeLockManager {

  private static final String TAG = "WakeLockManager";
  private static final String WAKE_LOCK_TAG = "ExoPlayer:WakeLockManager";
  private static final int UNREACTIVE_WAKELOCK_HANDLER_RELEASE_DELAY_MS = 1000;

  private final WakeLockManagerInternal wakeLockManagerInternal;
  private final HandlerWrapper wakeLockHandler;
  private final HandlerWrapper mainHandler;

  private boolean enabled;
  private boolean stayAwake;

  /**
   * Creates the wake lock manager with wake lock handling initially disabled.
   *
   * <p>This constructor may be called on any thread, provided there is a happens-before
   * relationship between construction and any subsequent use of this class.
   *
   * @param context A {@link Context}.
   * @param wakeLockLooper A background {@link Looper} to call wake lock system calls on.
   * @param clock The {@link Clock} to schedule handler messages.
   */
  public WakeLockManager(Context context, Looper wakeLockLooper, Clock clock) {
    this(context, wakeLockLooper, clock, /* initialEnabled= */ false);
  }

  /**
   * Creates the wake lock manager.
   *
   * <p>This constructor may be called on any thread, provided there is a happens-before
   * relationship between construction and any subsequent use of this class.
   *
   * @param context A {@link Context}.
   * @param wakeLockLooper A background {@link Looper} to call wake lock system calls on.
   * @param clock The {@link Clock} to schedule handler messages.
   * @param initialEnabled Whether wake lock handling is initially enabled.
   */
  public WakeLockManager(
      Context context, Looper wakeLockLooper, Clock clock, boolean initialEnabled) {
    wakeLockManagerInternal = new WakeLockManagerInternal(context.getApplicationContext());
    wakeLockHandler = clock.createHandler(wakeLockLooper, /* callback= */ null);
    mainHandler = clock.createHandler(Looper.getMainLooper(), /* callback= */ null);
    this.enabled = initialEnabled;
  }

  /**
   * Sets whether to enable the acquiring and releasing of the {@link WakeLock}.
   *
   * <p>When using {@link #WakeLockManager(Context, Looper, Clock)}, wake lock handling is initially
   * disabled. Enabling this will acquire the wake lock if necessary. Disabling this will release
   * the wake lock if it is held.
   *
   * <p>Enabling {@link WakeLock} requires the {@link android.Manifest.permission#WAKE_LOCK}.
   *
   * @param enabled True if the player should handle a {@link WakeLock}, false otherwise.
   */
  public void setEnabled(boolean enabled) {
    if (this.enabled == enabled) {
      return;
    }
    this.enabled = enabled;
    postUpdateWakeLock(enabled, stayAwake);
  }

  /**
   * Sets whether to acquire or release the {@link WakeLock}.
   *
   * <p>Please note this method requires wake lock handling to be enabled via the constructor or
   * {@link #setEnabled(boolean)} to actually have an impact on the {@link WakeLock}.
   *
   * @param stayAwake True if the player should acquire the {@link WakeLock}. False if the player
   *     should release.
   */
  public void setStayAwake(boolean stayAwake) {
    if (this.stayAwake == stayAwake) {
      return;
    }
    this.stayAwake = stayAwake;
    if (enabled) {
      postUpdateWakeLock(/* enabled= */ true, stayAwake);
    }
  }

  private void postUpdateWakeLock(boolean enabled, boolean stayAwake) {
    if (shouldAcquireWakelock(enabled, stayAwake)) {
      wakeLockHandler.post(() -> wakeLockManagerInternal.updateWakeLock(enabled, stayAwake));
    } else {
      // When we are about to release a wakelock, add emergency safeguard on main thread in case
      // the wakelock handler thread is unresponsive.
      AtomicBoolean emergencyReleaseNeeded = new AtomicBoolean(true);
      Runnable emergencyReleaseRunnable =
          () -> wakeLockManagerInternal.forceReleaseWakeLock(emergencyReleaseNeeded);
      mainHandler.postDelayed(
          emergencyReleaseRunnable, UNREACTIVE_WAKELOCK_HANDLER_RELEASE_DELAY_MS);
      wakeLockHandler.post(() -> {
        emergencyReleaseNeeded.set(false);
        mainHandler.removeCallbacks(emergencyReleaseRunnable);
        wakeLockManagerInternal.updateWakeLock(enabled, stayAwake);
      });
    }
  }

  private static boolean shouldAcquireWakelock(boolean enabled, boolean stayAwake) {
    return enabled && stayAwake;
  }

  /**
   * Internal wake lock state, accessed from the wake lock Looper, main Looper, and emergency
   * release thread.
   */
  private static final class WakeLockManagerInternal {

    private final Context applicationContext;

    private @MonotonicNonNull WakeLock wakeLock;

    public WakeLockManagerInternal(Context applicationContext) {
      this.applicationContext = applicationContext;
    }

    // WakelockTimeout suppressed because the time the wake lock is needed for is unknown (could be
    // listening to radio with screen off for multiple hours), therefore we can not determine a
    // reasonable timeout that would not affect the user.
    @SuppressLint("WakelockTimeout")
    private synchronized void updateWakeLock(boolean enabled, boolean stayAwake) {
      if (enabled && wakeLock == null) {
        if (applicationContext.checkSelfPermission(Manifest.permission.WAKE_LOCK)
            != PackageManager.PERMISSION_GRANTED) {
          Log.w(TAG, "WAKE_LOCK permission not granted, can't acquire wake lock for playback");
          return;
        }
        PowerManager powerManager =
            (PowerManager) applicationContext.getSystemService(Context.POWER_SERVICE);
        if (powerManager == null) {
          Log.w(TAG, "PowerManager is null, therefore not creating the WakeLock.");
          return;
        }
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG);
        wakeLock.setReferenceCounted(false);
      }

      if (wakeLock == null) {
        return;
      }

      if (shouldAcquireWakelock(enabled, stayAwake)) {
        wakeLock.acquire();
      } else {
        wakeLock.release();
      }
    }

    private void forceReleaseWakeLock(AtomicBoolean shouldForceRelease) {
      if (shouldForceRelease.get()) {
        new Thread(() -> forceReleaseWakeLockInternal(shouldForceRelease), WAKE_LOCK_TAG).start();
      }
    }

    private synchronized void forceReleaseWakeLockInternal(AtomicBoolean shouldForceRelease) {
      if (shouldForceRelease.get() && wakeLock != null) {
        wakeLock.release();
      }
    }
  }
}
