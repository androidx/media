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
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.shadows.ShadowLooper;

/** Unit tests for {@link AudioBecomingNoisyManager}. */
@RunWith(AndroidJUnit4.class)
public final class AudioBecomingNoisyManagerTest {

  private FakeBroadcastContext context;
  private HandlerThread backgroundThread;
  private AudioBecomingNoisyManager.Listener listener;

  @Before
  public void setUp() {
    context = new FakeBroadcastContext(ApplicationProvider.getApplicationContext());
    backgroundThread = new HandlerThread("AudioBecomingNoisyManagerTest:Bg");
    backgroundThread.start();
    listener = mock(AudioBecomingNoisyManager.Listener.class);
  }

  @After
  public void tearDown() {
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

  private void deliverBroadcast(String action) {
    context.sendBroadcast(new Intent(action));
    ShadowLooper.idleMainLooper();
  }

  private static final class FakeBroadcastContext extends ContextWrapper {

    final AtomicInteger registerAttemptCount = new AtomicInteger();
    final AtomicInteger unregisterAttemptCount = new AtomicInteger();
    volatile boolean throwOnRegister;
    volatile boolean throwOnUnregister;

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
      return super.registerReceiver(receiver, filter);
    }

    @Override
    public void unregisterReceiver(BroadcastReceiver receiver) {
      unregisterAttemptCount.incrementAndGet();
      super.unregisterReceiver(receiver);
      if (throwOnUnregister) {
        throw new IllegalArgumentException("Simulated unregister failure");
      }
    }
  }
}
