/*
 * Copyright 2025 The Android Open Source Project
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
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.util.concurrent.Uninterruptibles;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSystemClock;

/** Unit test for {@link WifiLockManager}. */
@RunWith(AndroidJUnit4.class)
public class WifiLockManagerTest {

  private Application context;
  private HandlerThread handlerThread;
  private WifiManager wifiManager;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    shadowOf(context).grantPermissions(Manifest.permission.WAKE_LOCK);
    handlerThread = new HandlerThread("wifiLockManagerTest");
    handlerThread.start();
    wifiManager = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
  }

  @After
  public void tearDown() {
    handlerThread.quit();
  }

  @Test
  public void stayAwakeFalse_wifiLockIsNeverHeld() {
    int initialLockCount = shadowOf(wifiManager).getActiveLockCount();
    WifiLockManager wifiLockManager =
        new WifiLockManager(context, handlerThread.getLooper(), Clock.DEFAULT);

    wifiLockManager.setEnabled(true);
    wifiLockManager.setStayAwake(false);
    shadowOf(handlerThread.getLooper()).idle();
    int lockCountWhenEnabled = shadowOf(wifiManager).getActiveLockCount();
    wifiLockManager.setEnabled(false);
    shadowOf(handlerThread.getLooper()).idle();
    int lockCountAfterDisable = shadowOf(wifiManager).getActiveLockCount();

    assertThat(lockCountWhenEnabled).isAtMost(initialLockCount);
    assertThat(lockCountAfterDisable).isAtMost(initialLockCount);
  }

  @Test
  public void stayAwakeTrue_wifiLockIsOnlyHeldWhenEnabled() {
    WifiLockManager wifiLockManager =
        new WifiLockManager(context, handlerThread.getLooper(), Clock.DEFAULT);
    wifiLockManager.setEnabled(true);
    shadowOf(handlerThread.getLooper()).idle();

    int initialLockCount = shadowOf(wifiManager).getActiveLockCount();
    wifiLockManager.setStayAwake(true);
    shadowOf(handlerThread.getLooper()).idle();
    int lockCountWhenStayAwake = shadowOf(wifiManager).getActiveLockCount();
    wifiLockManager.setEnabled(false);
    shadowOf(handlerThread.getLooper()).idle();
    int lockCountAfterDisable = shadowOf(wifiManager).getActiveLockCount();

    assertThat(lockCountWhenStayAwake).isGreaterThan(initialLockCount);
    assertThat(lockCountAfterDisable).isLessThan(lockCountWhenStayAwake);
  }

  @Test
  public void blockedWakeLockThread_wifiLockIsStillReleasedAfterTimeout() {
    WifiLockManager wifiLockManager =
        new WifiLockManager(context, handlerThread.getLooper(), Clock.DEFAULT);
    wifiLockManager.setEnabled(true);
    wifiLockManager.setStayAwake(true);
    shadowOf(handlerThread.getLooper()).idle();
    int lockCountWhenEnabled = shadowOf(wifiManager).getActiveLockCount();

    // Block the wake lock thread to prevent any progress.
    ConditionVariable blockedWakeLockThread = new ConditionVariable();
    new Handler(handlerThread.getLooper()).post(blockedWakeLockThread::blockUninterruptible);
    try {
      wifiLockManager.setEnabled(false);
      ShadowLooper.idleMainLooper();
      // Verify it didn't work yet.
      assertThat(shadowOf(wifiManager).getActiveLockCount()).isEqualTo(lockCountWhenEnabled);
      ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
      ShadowLooper.idleMainLooper();
      // Waiting for a background thread we can't control, so do a real time sleep.
      Uninterruptibles.sleepUninterruptibly(Duration.ofMillis(50));

      assertThat(shadowOf(wifiManager).getActiveLockCount()).isLessThan(lockCountWhenEnabled);
    } finally {
      blockedWakeLockThread.open();
    }

    // Verify that a slow background thread that unblocks itself can't cause any issues.
    shadowOf(handlerThread.getLooper()).idle();
    ShadowLooper.idleMainLooper();
    assertThat(shadowOf(wifiManager).getActiveLockCount()).isLessThan(lockCountWhenEnabled);
  }

  @Test
  public void normalReleaseThenReacquire_timeoutDoesNotReleaseWifiLock() {
    WifiLockManager wifiLockManager =
        new WifiLockManager(context, handlerThread.getLooper(), Clock.DEFAULT);
    wifiLockManager.setEnabled(true);
    shadowOf(handlerThread.getLooper()).idle();
    int initialLockCount = shadowOf(wifiManager).getActiveLockCount();
    wifiLockManager.setStayAwake(true);
    shadowOf(handlerThread.getLooper()).idle();
    int lockCountWhenStayAwake = shadowOf(wifiManager).getActiveLockCount();

    wifiLockManager.setEnabled(false);
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(shadowOf(Looper.getMainLooper()).getNextScheduledTaskTime())
        .isEqualTo(Duration.ZERO);

    wifiLockManager.setEnabled(true);
    shadowOf(handlerThread.getLooper()).idle();
    ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
    ShadowLooper.idleMainLooper();

    assertThat(lockCountWhenStayAwake).isGreaterThan(initialLockCount);
    assertThat(shadowOf(wifiManager).getActiveLockCount()).isEqualTo(lockCountWhenStayAwake);
  }

  @Test
  public void initialEnabledTrue_fromBackgroundThread_acquiresOnStayAwakeWithoutInitWork()
      throws Exception {
    int initialLockCount = shadowOf(wifiManager).getActiveLockCount();
    shadowOf(handlerThread.getLooper()).pause();
    ExecutorService executor = Executors.newSingleThreadExecutor();
    WifiLockManager wifiLockManager;
    try {
      wifiLockManager =
          executor
              .submit(() ->
                  new WifiLockManager(
                      context,
                      handlerThread.getLooper(),
                      Clock.DEFAULT,
                      /* initialEnabled= */ true))
              .get(5, SECONDS);
    } finally {
      executor.shutdownNow();
    }
    boolean backgroundLooperIdleAfterInit = shadowOf(handlerThread.getLooper()).isIdle();
    Duration nextMainLooperTaskTimeAfterInit =
        shadowOf(Looper.getMainLooper()).getNextScheduledTaskTime();
    shadowOf(handlerThread.getLooper()).idle();
    int lockCountBeforeStayAwake = shadowOf(wifiManager).getActiveLockCount();

    wifiLockManager.setStayAwake(true);
    shadowOf(handlerThread.getLooper()).idle();
    int lockCountWhenStayAwake = shadowOf(wifiManager).getActiveLockCount();
    wifiLockManager.setEnabled(false);
    shadowOf(handlerThread.getLooper()).idle();
    int lockCountAfterDisable = shadowOf(wifiManager).getActiveLockCount();

    assertThat(backgroundLooperIdleAfterInit).isTrue();
    assertThat(nextMainLooperTaskTimeAfterInit).isEqualTo(Duration.ZERO);
    assertThat(lockCountBeforeStayAwake).isEqualTo(initialLockCount);
    assertThat(lockCountWhenStayAwake).isGreaterThan(initialLockCount);
    assertThat(lockCountAfterDisable).isLessThan(lockCountWhenStayAwake);
  }

  @Test
  public void initialEnabledFalse_stayAwakeTrue_doesNotAcquireWifiLock() {
    int initialLockCount = shadowOf(wifiManager).getActiveLockCount();
    WifiLockManager wifiLockManager =
        new WifiLockManager(
            context, handlerThread.getLooper(), Clock.DEFAULT, /* initialEnabled= */ false);

    wifiLockManager.setStayAwake(true);
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(shadowOf(wifiManager).getActiveLockCount()).isEqualTo(initialLockCount);
  }
}
