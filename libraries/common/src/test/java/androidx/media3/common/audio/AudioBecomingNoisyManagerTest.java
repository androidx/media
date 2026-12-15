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
package androidx.media3.common.audio;

import static com.google.common.truth.Truth.assertThat;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.ConditionVariable;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSystemClock;

/** Unit tests for {@link AudioBecomingNoisyManager}. */
@RunWith(AndroidJUnit4.class)
public final class AudioBecomingNoisyManagerTest {

  private FakeBroadcastContext context;
  private HandlerThread backgroundThread;
  private AudioBecomingNoisyManager.Listener listener;
  private @Nullable ConditionVariable unblockBackgroundThread;

  @Before
  public void setUp() {
    context = new FakeBroadcastContext(ApplicationProvider.getApplicationContext());
    backgroundThread = new HandlerThread("AudioBecomingNoisyManagerTest:Bg");
    backgroundThread.start();
    listener = mock(AudioBecomingNoisyManager.Listener.class);
  }

  @After
  public void tearDown() {
    if (unblockBackgroundThread != null) {
      unblockBackgroundThread.open();
    }
    backgroundThread.quit();
  }

  @Test
  public void setEnabled_true_notifiesListenerOnBecomingNoisyBroadcast() {
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);

    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);

    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_false_doesNotNotifyListener() {
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();

    manager.setEnabled(false);
    shadowOf(backgroundThread.getLooper()).idle();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_true_ignoresOtherBroadcastActions() {
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();

    deliverBroadcast(Intent.ACTION_HEADSET_PLUG);

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_disabledBeforeEventHandled_doesNotNotifyListener() {
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();

    // Queue broadcast delivery (which posts callListenerIfEnabled to the end of main looper)
    // followed immediately by disabling the manager before callListenerIfEnabled executes.
    context.sendBroadcast(new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
    new Handler(Looper.getMainLooper()).post(() -> manager.setEnabled(false));
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_unchangedValue_isNoOp() {
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);

    manager.setEnabled(false);
    manager.setEnabled(true);
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();
    manager.setEnabled(false);
    manager.setEnabled(false);
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(context.registerAttemptCount.get()).isEqualTo(1);
    assertThat(context.unregisterAttemptCount.get()).isEqualTo(1);
  }

  @Test
  public void setEnabled_registerReceiverThrows_doesNotCrashAndSkipsUnregister() {
    context.throwOnRegister = true;
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);

    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();
    manager.setEnabled(false);
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(context.registerAttemptCount.get()).isEqualTo(1);
    assertThat(context.unregisterAttemptCount.get()).isEqualTo(0);

    context.throwOnRegister = false;
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);

    assertThat(context.registerAttemptCount.get()).isEqualTo(2);
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_unregisterReceiverThrows_doesNotCrashAndAllowsReenable() {
    context.throwOnUnregister = true;
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();

    manager.setEnabled(false);
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(context.unregisterAttemptCount.get()).isEqualTo(1);

    context.throwOnUnregister = false;
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);

    assertThat(context.registerAttemptCount.get()).isEqualTo(2);
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_blockedBackgroundThread_unregistersAfterTimeout() throws Exception {
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();
    ConditionVariable unblockBackgroundThread = blockLooper(backgroundThread.getLooper());
    CountDownLatch unregisterLatch = new CountDownLatch(1);
    context.unregisterLatch = unregisterLatch;

    manager.setEnabled(false);
    ShadowLooper.idleMainLooper();

    assertThat(context.activeReceivers).hasSize(1);
    ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
    ShadowLooper.idleMainLooper();
    assertThat(unregisterLatch.await(5, SECONDS)).isTrue();
    assertThat(context.activeReceivers).isEmpty();
    assertThat(context.unregisterAttemptCount.get()).isEqualTo(1);

    // Unblocking the background thread should not trigger a duplicate unregister or delivery.
    unblockBackgroundThread.open();
    shadowOf(backgroundThread.getLooper()).idle();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);

    assertThat(context.unregisterAttemptCount.get()).isEqualTo(1);
    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_reenabledAfterTimeout_reregistersWhenUnblocked() throws Exception {
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();
    ConditionVariable unblockBackgroundThread = blockLooper(backgroundThread.getLooper());
    CountDownLatch unregisterLatch = new CountDownLatch(1);
    context.unregisterLatch = unregisterLatch;

    manager.setEnabled(false);
    ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
    ShadowLooper.idleMainLooper();
    assertThat(unregisterLatch.await(5, SECONDS)).isTrue();
    assertThat(context.activeReceivers).isEmpty();

    manager.setEnabled(true);
    unblockBackgroundThread.open();
    shadowOf(backgroundThread.getLooper()).idle();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);

    assertThat(context.activeReceivers).hasSize(1);
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_normalUnregisterThenReenable_timeoutDoesNotUnregister() {
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();

    manager.setEnabled(false);
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(shadowOf(Looper.getMainLooper()).getNextScheduledTaskTime())
        .isEqualTo(Duration.ZERO);

    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();
    ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
    ShadowLooper.idleMainLooper();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);

    assertThat(context.activeReceivers).hasSize(1);
    assertThat(context.unregisterAttemptCount.get()).isEqualTo(1);
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_toggledBeforeEventHandled_ignoresStaleBroadcast() {
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();

    // Queue broadcast delivery (which posts callListenerIfEnabled to the end of main looper)
    // followed immediately by disabling and re-enabling before callListenerIfEnabled executes.
    context.sendBroadcast(new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
    new Handler(Looper.getMainLooper())
        .post(() -> {
          manager.setEnabled(false);
          manager.setEnabled(true);
        });
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();

    verify(listener, never()).onAudioBecomingNoisy();

    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);

    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_disabledWhileBackgroundBlocked_ignoresBroadcast() throws Exception {
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();
    ConditionVariable unblockBackgroundThread = blockLooper(backgroundThread.getLooper());

    manager.setEnabled(false);
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    unblockBackgroundThread.open();
    shadowOf(backgroundThread.getLooper()).idle();

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_reenabledBeforeDisabledBroadcastHandled_ignoresStaleBroadcast()
      throws Exception {
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();
    ConditionVariable unblockBackgroundThread = blockLooper(backgroundThread.getLooper());
    manager.setEnabled(false);

    // Queue broadcast delivery while disabled (which posts callListenerIfEnabled to the end of
    // main looper) followed immediately by re-enabling before callListenerIfEnabled executes.
    context.sendBroadcast(new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
    new Handler(Looper.getMainLooper()).post(() -> manager.setEnabled(true));
    ShadowLooper.idleMainLooper();
    unblockBackgroundThread.open();
    shadowOf(backgroundThread.getLooper()).idle();

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_enabledThenDisabledWhileBlocked_skipsRegistration() throws Exception {
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);
    ConditionVariable unblockBackgroundThread = blockLooper(backgroundThread.getLooper());

    manager.setEnabled(true);
    manager.setEnabled(false);
    unblockBackgroundThread.open();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(context.registerAttemptCount.get()).isEqualTo(0);
    assertThat(context.unregisterAttemptCount.get()).isEqualTo(0);
    assertThat(context.activeReceivers).isEmpty();
  }

  @Test
  public void setEnabled_toggleBurstWhenRegisterThrows_attemptsRegistrationOnce() throws Exception {
    context.throwOnRegister = true;
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);
    ConditionVariable unblockBackgroundThread = blockLooper(backgroundThread.getLooper());

    manager.setEnabled(true);
    manager.setEnabled(false);
    manager.setEnabled(true);
    unblockBackgroundThread.open();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(context.registerAttemptCount.get()).isEqualTo(1);
    assertThat(context.unregisterAttemptCount.get()).isEqualTo(0);
  }

  @Test
  public void setEnabled_reenabledBeforeTimeout_cancelsPendingUnregister() throws Exception {
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();
    ShadowLooper.idleMainLooper();
    ConditionVariable unblockBackgroundThread = blockLooper(backgroundThread.getLooper());

    manager.setEnabled(false);
    manager.setEnabled(true);
    Duration nextMainLooperTaskTime = shadowOf(Looper.getMainLooper()).getNextScheduledTaskTime();
    ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
    ShadowLooper.idleMainLooper();
    unblockBackgroundThread.open();
    shadowOf(backgroundThread.getLooper()).idle();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);

    assertThat(nextMainLooperTaskTime).isEqualTo(Duration.ZERO);
    assertThat(context.registerAttemptCount.get()).isEqualTo(1);
    assertThat(context.unregisterAttemptCount.get()).isEqualTo(0);
    assertThat(context.activeReceivers).hasSize(1);
    verify(listener).onAudioBecomingNoisy();
  }

  private ConditionVariable blockLooper(Looper looper) throws Exception {
    ConditionVariable blockerEntered = new ConditionVariable();
    ConditionVariable unblock = new ConditionVariable();
    unblockBackgroundThread = unblock;
    new Handler(looper)
        .post(() -> {
          blockerEntered.open();
          unblock.blockUninterruptible();
        });
    assertThat(blockerEntered.block(/* timeoutMs= */ 5000)).isTrue();
    return unblock;
  }

  private void deliverBroadcast(String action) {
    context.sendBroadcast(new Intent(action));
    ShadowLooper.idleMainLooper();
  }

  private static final class FakeBroadcastContext extends ContextWrapper {

    final AtomicInteger registerAttemptCount = new AtomicInteger();
    final AtomicInteger unregisterAttemptCount = new AtomicInteger();
    final Set<BroadcastReceiver> activeReceivers = Collections.synchronizedSet(new HashSet<>());
    volatile boolean throwOnRegister;
    volatile boolean throwOnUnregister;
    volatile @Nullable CountDownLatch unregisterLatch;

    FakeBroadcastContext(Context base) {
      super(base);
    }

    @Override
    public Context getApplicationContext() {
      return this;
    }

    @SuppressLint(
        "UnspecifiedRegisterReceiverFlag") // Overriding two-arg overload used for protected system
    // broadcasts.
    @Override
    public @Nullable Intent registerReceiver(
        @Nullable BroadcastReceiver receiver, IntentFilter filter) {
      registerAttemptCount.incrementAndGet();
      if (throwOnRegister) {
        throw new IllegalStateException("Simulated register failure");
      }
      if (receiver != null) {
        activeReceivers.add(receiver);
      }
      return super.registerReceiver(receiver, filter);
    }

    @Override
    public void unregisterReceiver(BroadcastReceiver receiver) {
      unregisterAttemptCount.incrementAndGet();
      activeReceivers.remove(receiver);
      try {
        super.unregisterReceiver(receiver);
        if (throwOnUnregister) {
          throw new IllegalArgumentException("Simulated unregister failure");
        }
      } finally {
        CountDownLatch latch = unregisterLatch;
        if (latch != null) {
          latch.countDown();
        }
      }
    }
  }
}
