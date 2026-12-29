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

import static com.google.common.base.Preconditions.checkNotNull;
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
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.ForwardingPlayer;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Player;
import androidx.media3.common.SimpleBasePlayer;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.ConditionVariable;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableList;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSystemClock;

/** Unit tests for {@link AudioBecomingNoisyManager}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class AudioBecomingNoisyManagerTest {

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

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
    AudioBecomingNoisyManager manager = createDeprecatedManager();

    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);

    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_false_doesNotNotifyListener() {
    AudioBecomingNoisyManager manager = createDeprecatedManager();
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();

    manager.setEnabled(false);
    shadowOf(backgroundThread.getLooper()).idle();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_true_ignoresOtherBroadcastActions() {
    AudioBecomingNoisyManager manager = createDeprecatedManager();
    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();

    deliverBroadcast(Intent.ACTION_HEADSET_PLUG);

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_disabledBeforeEventHandled_doesNotNotifyListener() {
    AudioBecomingNoisyManager manager = createDeprecatedManager();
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
    AudioBecomingNoisyManager manager = createDeprecatedManager();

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
    AudioBecomingNoisyManager manager = createDeprecatedManager();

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
    AudioBecomingNoisyManager manager = createDeprecatedManager();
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
    AudioBecomingNoisyManager manager = createDeprecatedManager();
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
    AudioBecomingNoisyManager manager = createDeprecatedManager();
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
    AudioBecomingNoisyManager manager = createDeprecatedManager();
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
    AudioBecomingNoisyManager manager = createDeprecatedManager();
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
    AudioBecomingNoisyManager manager = createDeprecatedManager();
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
    AudioBecomingNoisyManager manager = createDeprecatedManager();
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
    AudioBecomingNoisyManager manager = createDeprecatedManager();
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
    AudioBecomingNoisyManager manager = createDeprecatedManager();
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
    AudioBecomingNoisyManager manager = createDeprecatedManager();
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

  @Test
  public void setEnabled_withPlayerWhileIdle_doesNotRegister() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);

    manager.setEnabled(true);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhileIdle = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhileIdle).isFalse();
    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_readyWithPlayWhenReady_notifiesListener() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);

    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhilePlaying = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhilePlaying).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_bufferingWithPlayWhenReady_notifiesListener() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);

    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_BUFFERING);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhileBuffering = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhileBuffering).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_pausedEndedOrIdle_unregistersReceiver() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    setPlaybackState(player, /* playWhenReady= */ false, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhenPaused = !context.activeReceivers.isEmpty();
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_BUFFERING);
    shadowOf(backgroundThread.getLooper()).idle();
    setPlaybackState(player, /* playWhenReady= */ false, Player.STATE_BUFFERING);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhenPausedBuffering = !context.activeReceivers.isEmpty();
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_ENDED);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhenEnded = !context.activeReceivers.isEmpty();
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_IDLE);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhenIdle = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhenPaused).isFalse();
    assertThat(registeredWhenPausedBuffering).isFalse();
    assertThat(registeredWhenEnded).isFalse();
    assertThat(registeredWhenIdle).isFalse();
    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_withPlayerToggledWhilePlaying_updatesRegistration() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredInitially = !context.activeReceivers.isEmpty();

    manager.setEnabled(true);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterEnable = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.setEnabled(false);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterDisable = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredInitially).isFalse();
    assertThat(registeredAfterEnable).isTrue();
    assertThat(registeredAfterDisable).isFalse();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_alreadyPlayingPlayer_registersAfterSync() {
    TestPlayer player = new TestPlayer();
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);

    AudioBecomingNoisyManager manager =
        createPlayerManager(
            player, AudioBecomingNoisyManager.MODE_ENABLED, /* initialAutoModeEligible= */ true);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterSync = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredAfterSync).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_enabledFromBackgroundThread_registersAfterSync() throws Exception {
    TestPlayer player = new TestPlayer();
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);

    AudioBecomingNoisyManager manager =
        createPlayerManagerOnBackgroundThread(
            player, AudioBecomingNoisyManager.MODE_ENABLED, /* initialAutoModeEligible= */ true);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterSync = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredAfterSync).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_pausedBeforeEventHandled_ignoresStaleBroadcast() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    // Queue broadcast delivery, then pause and resume as sibling main-looper posts. Broadcast
    // delivery posts callListenerIfEnabled behind both pause and resume, so pause must cancel the
    // stale callback before resume re-enables the receiver.
    Handler mainHandler = new Handler(Looper.getMainLooper());
    context.sendBroadcast(new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
    mainHandler.post(() ->
        player.setStateInline(
            player
                .buildUponState()
                .setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .build()));
    mainHandler.post(() ->
        player.setStateInline(
            player
                .buildUponState()
                .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .build()));
    ShadowLooper.idleMainLooper();
    advanceMainLooperByMs(50);
    shadowOf(backgroundThread.getLooper()).idle();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void release_whilePlaying_unregistersAndIgnoresSubsequentUpdates() {
    TestPlayer player = new TestPlayer();
    Set<Player.Listener> registeredListeners = new HashSet<>();
    Player trackingPlayer =
        new ForwardingPlayer(player) {
          @Override
          public void addListener(Player.Listener listener) {
            registeredListeners.add(listener);
            super.addListener(listener);
          }

          @Override
          public void removeListener(Player.Listener listener) {
            registeredListeners.remove(listener);
            super.removeListener(listener);
          }
        };
    AudioBecomingNoisyManager manager = createPlayerManager(trackingPlayer);
    int listenerCountBeforeRelease = registeredListeners.size();
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    manager.release();
    int listenerCountAfterRelease = registeredListeners.size();
    manager.setEnabled(false);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ false, Player.STATE_IDLE);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    setVolume(player, 0f);
    setVolume(player, 1f);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterRelease = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);

    assertThat(listenerCountBeforeRelease).isEqualTo(1);
    assertThat(listenerCountAfterRelease).isEqualTo(0);
    assertThat(registeredAfterRelease).isFalse();
    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_volumeZeroWhilePlaying_unregistersUntilNonZero() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    setVolume(player, 0f);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhenMuted = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    setVolume(player, 0.5f);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterUnmute = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhenMuted).isFalse();
    assertThat(registeredAfterUnmute).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_volumeZeroBeforePlaying_doesNotRegisterUntilNonZero() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setVolume(player, 0f);

    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhileMuted = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    setVolume(player, 0.25f);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterUnmute = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhileMuted).isFalse();
    assertThat(registeredAfterUnmute).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_initiallyMutedPlayingPlayer_doesNotRegisterAfterSync() {
    TestPlayer player = new TestPlayer();
    player.setState(
        player
            .buildUponState()
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setVolume(0f)
            .build());

    AudioBecomingNoisyManager manager =
        createPlayerManager(
            player, AudioBecomingNoisyManager.MODE_ENABLED, /* initialAutoModeEligible= */ true);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhileMuted = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhileMuted).isFalse();
    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_volumePositiveToPositive_keepsReceiverRegistered() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    setVolume(player, 0.5f);
    setVolume(player, 0.2f);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterVolumeChange = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredAfterVolumeChange).isTrue();
    assertThat(context.registerAttemptCount.get()).isEqualTo(1);
    assertThat(context.unregisterAttemptCount.get()).isEqualTo(1);
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_getVolumeCommandUnavailable_registersUntilAvailable() {
    TestPlayer player = new TestPlayer();
    player.setState(
        player
            .buildUponState()
            .setAvailableCommands(
                new Player.Commands.Builder().add(Player.COMMAND_GET_TIMELINE).build())
            .setVolume(0f)
            .build());
    // TODO(b/598504043): Replace with SimpleBasePlayer.setThrowWhenCommandUnavailable once
    // supported for COMMAND_GET_* getters.
    Player guardedPlayer =
        new ForwardingPlayer(player) {
          @Override
          public float getVolume() {
            assertThat(isCommandAvailable(Player.COMMAND_GET_VOLUME)).isTrue();
            return super.getVolume();
          }
        };
    AudioBecomingNoisyManager manager = createPlayerManager(guardedPlayer);
    manager.setEnabled(true);

    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWithoutCommand = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    player.setState(
        player
            .buildUponState()
            .setAvailableCommands(
                new Player.Commands.Builder()
                    .addAll(Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_VOLUME)
                    .build())
            .build());
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWithCommand = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    player.setState(
        player
            .buildUponState()
            .setAvailableCommands(
                new Player.Commands.Builder().add(Player.COMMAND_GET_TIMELINE).build())
            .build());
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterCommandRemoved = !context.activeReceivers.isEmpty();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWithoutCommand).isTrue();
    assertThat(registeredWithCommand).isFalse();
    assertThat(registeredAfterCommandRemoved).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_volumeZeroWhenFlagDisabled_keepsReceiverRegistered() {
    Flags.disableFlag(Flags.FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING);
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    setVolume(player, 0f);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhenMuted = !context.activeReceivers.isEmpty();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhenMuted).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_videoOnlyTracks_unregistersUntilAudioSelected() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    setTracks(player, createVideoOnlyTracks());
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWithVideoOnly = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    setTracks(player, createVideoAndAudioTracks(/* audioSelected= */ true, C.FORMAT_HANDLED));
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWithAudio = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWithVideoOnly).isFalse();
    assertThat(registeredWithAudio).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_tracksEmpty_carriesOverAudioTrackState() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    setTracks(player, createVideoAndAudioTracks(/* audioSelected= */ true, C.FORMAT_HANDLED));
    shadowOf(backgroundThread.getLooper()).idle();

    setTracks(player, Tracks.EMPTY);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterAudioEmpty = !context.activeReceivers.isEmpty();
    setTracks(player, createVideoOnlyTracks());
    shadowOf(backgroundThread.getLooper()).idle();
    setTracks(player, Tracks.EMPTY);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterVideoOnlyEmpty = !context.activeReceivers.isEmpty();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredAfterAudioEmpty).isTrue();
    assertThat(registeredAfterVideoOnlyEmpty).isFalse();
  }

  @Test
  public void playerConstructor_idleAfterVideoOnly_preservesAudioTrackState() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    setTracks(player, createVideoOnlyTracks());
    shadowOf(backgroundThread.getLooper()).idle();

    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_IDLE);
    setTracks(player, Tracks.EMPTY);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_BUFFERING);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterIdle = !context.activeReceivers.isEmpty();
    setTracks(player, createVideoAndAudioTracks(/* audioSelected= */ true, C.FORMAT_HANDLED));
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredOnceAudioSelected = !context.activeReceivers.isEmpty();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredAfterIdle).isFalse();
    assertThat(registeredOnceAudioSelected).isTrue();
  }

  @Test
  public void playerConstructor_audioDisabledInParameters_unregistersUntilReenabled() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    setTracks(player, createVideoAndAudioTracks(/* audioSelected= */ true, C.FORMAT_HANDLED));
    shadowOf(backgroundThread.getLooper()).idle();

    setAudioTrackDisabled(player, /* disabled= */ true);
    setTracks(player, createVideoAndAudioTracks(/* audioSelected= */ false, C.FORMAT_HANDLED));
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhenDisabled = !context.activeReceivers.isEmpty();
    setAudioTrackDisabled(player, /* disabled= */ false);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredBeforeTracksRepopulated = !context.activeReceivers.isEmpty();
    setTracks(player, createVideoAndAudioTracks(/* audioSelected= */ true, C.FORMAT_HANDLED));
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterAudioReselected = !context.activeReceivers.isEmpty();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhenDisabled).isFalse();
    assertThat(registeredBeforeTracksRepopulated).isFalse();
    assertThat(registeredAfterAudioReselected).isTrue();
  }

  @Test
  public void playerConstructor_audioDisabledAndReenabledBeforeTracks_updatesRegistration() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setAudioTrackDisabled(player, /* disabled= */ true);

    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_BUFFERING);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhenDisabled = !context.activeReceivers.isEmpty();
    setAudioTrackDisabled(player, /* disabled= */ false);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterReenable = !context.activeReceivers.isEmpty();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhenDisabled).isFalse();
    assertThat(registeredAfterReenable).isTrue();
  }

  @Test
  public void playerConstructor_audioDisabledAndReenabledSameTick_keepsRegistered() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    setTracks(player, createVideoAndAudioTracks(/* audioSelected= */ true, C.FORMAT_HANDLED));
    shadowOf(backgroundThread.getLooper()).idle();

    player.setStateInline(
        player
            .buildUponState()
            .setTrackSelectionParameters(
                TrackSelectionParameters.DEFAULT
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build())
            .build());
    player.setStateInline(
        player
            .buildUponState()
            .setTrackSelectionParameters(TrackSelectionParameters.DEFAULT)
            .build());
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterToggle = !context.activeReceivers.isEmpty();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredAfterToggle).isTrue();
  }

  @Test
  public void playerConstructor_initiallyDisabledAudioParameters_doesNotRegisterAfterSync() {
    TestPlayer player = new TestPlayer();
    player.setState(
        player
            .buildUponState()
            .setPlaybackState(Player.STATE_BUFFERING)
            .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setTrackSelectionParameters(
                TrackSelectionParameters.DEFAULT
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build())
            .build());

    AudioBecomingNoisyManager manager =
        createPlayerManager(
            player, AudioBecomingNoisyManager.MODE_ENABLED, /* initialAutoModeEligible= */ true);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhileDisabled = !context.activeReceivers.isEmpty();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhileDisabled).isFalse();
  }

  @Test
  public void playerConstructor_scrubbingDisablesAudioFlagDisabled_preservesSelection() {
    Flags.disableFlag(Flags.FLAG_KEEP_TRACKS_SELECTED_DURING_SCRUBBING);
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    setTracks(player, createVideoAndAudioTracks(/* audioSelected= */ true, C.FORMAT_HANDLED));
    shadowOf(backgroundThread.getLooper()).idle();

    player.setState(
        player
            .buildUponState()
            .setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_SCRUBBING)
            .setPlaylist(
                ImmutableList.of(
                    new SimpleBasePlayer.MediaItemData.Builder("uid")
                        .setTracks(
                            createVideoAndAudioTracks(/* audioSelected= */ false, C.FORMAT_HANDLED))
                        .build()))
            .build());
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredDuringAudioScrub = !context.activeReceivers.isEmpty();
    setTracks(player, createVideoOnlyTracks());
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterSeekingToVideoOnly = !context.activeReceivers.isEmpty();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredDuringAudioScrub).isTrue();
    assertThat(registeredAfterSeekingToVideoOnly).isFalse();
  }

  @Test
  public void playerConstructor_scrubbingDisablesAudioFlagEnabled_unregistersReceiver() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    setTracks(player, createVideoAndAudioTracks(/* audioSelected= */ true, C.FORMAT_HANDLED));
    shadowOf(backgroundThread.getLooper()).idle();

    player.setState(
        player
            .buildUponState()
            .setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_SCRUBBING)
            .setPlaylist(
                ImmutableList.of(
                    new SimpleBasePlayer.MediaItemData.Builder("uid")
                        .setTracks(
                            createVideoAndAudioTracks(/* audioSelected= */ false, C.FORMAT_HANDLED))
                        .build()))
            .build());
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredDuringAudioScrub = !context.activeReceivers.isEmpty();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredDuringAudioScrub).isFalse();
    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_scrubbingUnsupportedAudioFlagDisabled_unregisters() {
    Flags.disableFlag(Flags.FLAG_KEEP_TRACKS_SELECTED_DURING_SCRUBBING);
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    setTracks(player, createVideoAndAudioTracks(/* audioSelected= */ true, C.FORMAT_HANDLED));
    shadowOf(backgroundThread.getLooper()).idle();

    player.setState(
        player
            .buildUponState()
            .setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_SCRUBBING)
            .setPlaylist(
                ImmutableList.of(
                    new SimpleBasePlayer.MediaItemData.Builder("uid")
                        .setTracks(
                            createVideoAndAudioTracks(
                                /* audioSelected= */ false, C.FORMAT_UNSUPPORTED_SUBTYPE))
                        .build()))
            .build());
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWithUnsupportedAudio = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWithUnsupportedAudio).isFalse();
    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_scrubbingExitBeforeReselectFlagDisabled_keepsRegistered() {
    Flags.disableFlag(Flags.FLAG_KEEP_TRACKS_SELECTED_DURING_SCRUBBING);
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    setTracks(player, createVideoAndAudioTracks(/* audioSelected= */ true, C.FORMAT_HANDLED));
    shadowOf(backgroundThread.getLooper()).idle();
    player.setState(
        player
            .buildUponState()
            .setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_SCRUBBING)
            .setPlaylist(
                ImmutableList.of(
                    new SimpleBasePlayer.MediaItemData.Builder("uid")
                        .setTracks(
                            createVideoAndAudioTracks(/* audioSelected= */ false, C.FORMAT_HANDLED))
                        .build()))
            .build());
    shadowOf(backgroundThread.getLooper()).idle();

    player.setState(
        player
            .buildUponState()
            .setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_NONE)
            .setVolume(0.5f)
            .build());
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredBeforeReselection = !context.activeReceivers.isEmpty();
    int unregisterCountBeforeRelease = context.unregisterAttemptCount.get();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredBeforeReselection).isTrue();
    assertThat(unregisterCountBeforeRelease).isEqualTo(0);
  }

  @Test
  public void playerConstructor_getTracksCommandUnavailable_registersUntilAvailable() {
    TestPlayer player = new TestPlayer();
    player.setState(
        player
            .buildUponState()
            .setAvailableCommands(
                new Player.Commands.Builder()
                    .addAll(Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_VOLUME)
                    .build())
            .setPlaylist(
                ImmutableList.of(
                    new SimpleBasePlayer.MediaItemData.Builder("uid")
                        .setTracks(createVideoOnlyTracks())
                        .build()))
            .build());
    // TODO(b/598504043): Replace with SimpleBasePlayer.setThrowWhenCommandUnavailable once
    // supported for COMMAND_GET_* getters.
    Player guardedPlayer =
        new ForwardingPlayer(player) {
          @Override
          public Tracks getCurrentTracks() {
            assertThat(isCommandAvailable(Player.COMMAND_GET_TRACKS)).isTrue();
            return super.getCurrentTracks();
          }
        };
    AudioBecomingNoisyManager manager = createPlayerManager(guardedPlayer);
    manager.setEnabled(true);

    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWithoutCommand = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    player.setState(
        player
            .buildUponState()
            .setAvailableCommands(
                new Player.Commands.Builder()
                    .addAll(
                        Player.COMMAND_GET_TIMELINE,
                        Player.COMMAND_GET_VOLUME,
                        Player.COMMAND_GET_TRACKS)
                    .build())
            .build());
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWithCommand = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    player.setState(
        player
            .buildUponState()
            .setAvailableCommands(
                new Player.Commands.Builder()
                    .addAll(Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_VOLUME)
                    .build())
            .build());
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterCommandRemoved = !context.activeReceivers.isEmpty();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWithoutCommand).isTrue();
    assertThat(registeredWithCommand).isFalse();
    assertThat(registeredAfterCommandRemoved).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_becomingNoisy_notifiesAfter50MsDelay() {
    AtomicInteger notificationCount = new AtomicInteger();
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context,
            player,
            backgroundThread.getLooper(),
            notificationCount::incrementAndGet,
            Clock.DEFAULT,
            AudioBecomingNoisyManager.MODE_ENABLED,
            /* initialAutoModeEligible= */ true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    int countAt0Ms = notificationCount.get();
    advanceMainLooperByMs(49);
    int countAt49Ms = notificationCount.get();
    advanceMainLooperByMs(1);
    int countAt50Ms = notificationCount.get();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(countAt0Ms).isEqualTo(0);
    assertThat(countAt49Ms).isEqualTo(0);
    assertThat(countAt50Ms).isEqualTo(1);
  }

  @Test
  public void playerConstructor_duplicateBroadcastsWithinDelay_resetsDelayAndNotifiesOnce() {
    AtomicInteger notificationCount = new AtomicInteger();
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context,
            player,
            backgroundThread.getLooper(),
            notificationCount::incrementAndGet,
            Clock.DEFAULT,
            AudioBecomingNoisyManager.MODE_ENABLED,
            /* initialAutoModeEligible= */ true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    advanceMainLooperByMs(20);
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    advanceMainLooperByMs(30);
    int countAt50Ms = notificationCount.get();
    advanceMainLooperByMs(19);
    int countAt69Ms = notificationCount.get();
    advanceMainLooperByMs(1);
    int countAt70Ms = notificationCount.get();
    advanceMainLooperByMs(50);
    int countAt120Ms = notificationCount.get();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(countAt50Ms).isEqualTo(0);
    assertThat(countAt69Ms).isEqualTo(0);
    assertThat(countAt70Ms).isEqualTo(1);
    assertThat(countAt120Ms).isEqualTo(1);
  }

  @Test
  public void playerConstructor_pausedAndResumedDuringDelay_cancelsNotification() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    advanceMainLooperByMs(20);
    setPlaybackState(player, /* playWhenReady= */ false, Player.STATE_READY);
    advanceMainLooperByMs(10);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    advanceMainLooperByMs(50);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_mutedDuringDelay_cancelsNotification() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    advanceMainLooperByMs(20);
    setVolume(player, 0f);
    advanceMainLooperByMs(50);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_stoppedDuringDelay_cancelsNotification() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    advanceMainLooperByMs(20);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_IDLE);
    advanceMainLooperByMs(50);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_videoOnlyTracksDuringDelay_cancelsNotification() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    advanceMainLooperByMs(20);
    setTracks(player, createVideoOnlyTracks());
    advanceMainLooperByMs(50);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_disabledDuringDelay_cancelsNotification() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    advanceMainLooperByMs(20);
    manager.setEnabled(false);
    advanceMainLooperByMs(50);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_releasedDuringDelay_cancelsNotification() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    advanceMainLooperByMs(20);
    manager.release();
    advanceMainLooperByMs(50);
    shadowOf(backgroundThread.getLooper()).idle();

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_volumeChangeDuringDelay_stillNotifiesAt50Ms() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    advanceMainLooperByMs(20);
    setVolume(player, 0.5f);
    advanceMainLooperByMs(30);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_videoOnlyWhenFlagDisabled_keepsReceiverRegistered() {
    Flags.disableFlag(Flags.FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING);
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(true);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    setTracks(player, createVideoOnlyTracks());
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWithVideoOnly = !context.activeReceivers.isEmpty();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWithVideoOnly).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_withPlayerFlagDisabled_registersRegardlessOfState() {
    Flags.disableFlag(Flags.FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING);
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);

    manager.setEnabled(true);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhileIdle = !context.activeReceivers.isEmpty();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    setPlaybackState(player, /* playWhenReady= */ false, Player.STATE_IDLE);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterIdleTransition = !context.activeReceivers.isEmpty();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhileIdle).isTrue();
    assertThat(registeredAfterIdleTransition).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setEnabled_withPlayerFlagDisabledWhileIdle_updatesRegistration() {
    Flags.disableFlag(Flags.FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING);
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);

    manager.setEnabled(true);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterEnable = !context.activeReceivers.isEmpty();
    manager.setEnabled(false);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterDisable = !context.activeReceivers.isEmpty();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredAfterEnable).isTrue();
    assertThat(registeredAfterDisable).isFalse();
  }

  @Test
  public void playerConstructor_enabledFlagDisabled_registersImmediately() {
    Flags.disableFlag(Flags.FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING);
    TestPlayer player = new TestPlayer();

    AudioBecomingNoisyManager manager =
        createPlayerManager(
            player, AudioBecomingNoisyManager.MODE_ENABLED, /* initialAutoModeEligible= */ true);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhileIdle = !context.activeReceivers.isEmpty();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhileIdle).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setMode_autoWhilePlaying_notifiesAfterDelay() {
    AtomicInteger notificationCount = new AtomicInteger();
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager =
        new AudioBecomingNoisyManager(
            context,
            player,
            backgroundThread.getLooper(),
            notificationCount::incrementAndGet,
            Clock.DEFAULT,
            AudioBecomingNoisyManager.MODE_DISABLED,
            /* initialAutoModeEligible= */ true);
    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    boolean registeredWhilePlaying = !context.activeReceivers.isEmpty();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    int countAt0ms = notificationCount.get();
    advanceMainLooperByMs(50);
    int countAt50ms = notificationCount.get();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhilePlaying).isTrue();
    assertThat(countAt0ms).isEqualTo(0);
    assertThat(countAt50ms).isEqualTo(1);
  }

  @Test
  public void setMode_autoWhileIdle_doesNotRegister() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);

    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhileIdle = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhileIdle).isFalse();
    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setMode_autoWhenOnlyWhenPlayingFlagDisabled_doesNotRegister() {
    Flags.disableFlag(Flags.FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING);
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);

    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhilePlaying = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhilePlaying).isFalse();
    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setMode_autoToDisabledDuringDelay_cancelsNotification() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    advanceMainLooperByMs(20);
    manager.setMode(AudioBecomingNoisyManager.MODE_DISABLED);
    advanceMainLooperByMs(50);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setMode_autoAndEnabledWhenEligible_keepsRegisteredWithoutChurn() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    manager.setMode(AudioBecomingNoisyManager.MODE_ENABLED);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    int registersBeforeRelease = context.registerAttemptCount.get();
    int unregistersBeforeRelease = context.unregisterAttemptCount.get();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registersBeforeRelease).isEqualTo(1);
    assertThat(unregistersBeforeRelease).isEqualTo(0);
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setMode_enabledWithIneligibleAutoState_registersUntilReturnedToAuto() {
    TestPlayer player = new TestPlayer();
    setAudioAttributes(player, C.USAGE_ALARM);
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredInAuto = !context.activeReceivers.isEmpty();

    manager.setEnabled(true);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhenEnabled = !context.activeReceivers.isEmpty();
    manager.setAutoModeEligible(false);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterIneligibleInEnabled = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    setAudioAttributes(player, C.USAGE_MEDIA);
    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterReturningToAuto = !context.activeReceivers.isEmpty();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredInAuto).isFalse();
    assertThat(registeredWhenEnabled).isTrue();
    assertThat(registeredAfterIneligibleInEnabled).isTrue();
    assertThat(registeredAfterReturningToAuto).isFalse();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setAutoModeEligible_inDisabledMode_doesNotRegister() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setEnabled(false);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);

    manager.setAutoModeEligible(false);
    manager.setAutoModeEligible(true);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhileDisabled = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhileDisabled).isFalse();
    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_autoFromBackgroundThread_registersAfterSync() throws Exception {
    TestPlayer player = new TestPlayer();
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);

    AudioBecomingNoisyManager manager =
        createPlayerManagerOnBackgroundThread(
            player, AudioBecomingNoisyManager.MODE_AUTO, /* initialAutoModeEligible= */ true);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterSync = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredAfterSync).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void playerConstructor_autoIneligibleFromBackgroundThread_doesNotRegister()
      throws Exception {
    TestPlayer player = new TestPlayer();
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);

    AudioBecomingNoisyManager manager =
        createPlayerManagerOnBackgroundThread(
            player, AudioBecomingNoisyManager.MODE_AUTO, /* initialAutoModeEligible= */ false);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterSync = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredAfterSync).isFalse();
    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setMode_autoWithDeprecatedConstructor_respectsAutoModeEligible() {
    AudioBecomingNoisyManager manager = createDeprecatedManager();

    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredInitially = !context.activeReceivers.isEmpty();
    manager.setAutoModeEligible(false);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhenIneligible = !context.activeReceivers.isEmpty();
    manager.setAutoModeEligible(true);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhenEligibleAgain = !context.activeReceivers.isEmpty();
    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredInitially).isTrue();
    assertThat(registeredWhenIneligible).isFalse();
    assertThat(registeredWhenEligibleAgain).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void release_inAutoMode_unregistersAndIgnoresSubsequentSetters() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    manager.release();
    manager.setAutoModeEligible(false);
    manager.setAutoModeEligible(true);
    setAudioAttributes(player, C.USAGE_ALARM);
    setAudioAttributes(player, C.USAGE_MEDIA);
    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterRelease = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);

    assertThat(registeredAfterRelease).isFalse();
    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setMode_autoWithUsageMediaAndUnknown_keepsRegisteredWithoutChurn() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    advanceMainLooperByMs(20);
    setAudioAttributes(player, C.USAGE_UNKNOWN);
    shadowOf(backgroundThread.getLooper()).idle();
    advanceMainLooperByMs(30);
    int registersBeforeRelease = context.registerAttemptCount.get();
    int unregistersBeforeRelease = context.unregisterAttemptCount.get();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registersBeforeRelease).isEqualTo(1);
    assertThat(unregistersBeforeRelease).isEqualTo(0);
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setMode_autoWithNonMediaAudioUsage_doesNotRegister(
      @TestParameter NonMediaAudioUsage nonMediaUsage) {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    setAudioAttributes(player, nonMediaUsage.usage);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWithNonMediaUsage = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    setAudioAttributes(player, C.USAGE_MEDIA);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWithMediaUsage = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWithNonMediaUsage).isFalse();
    assertThat(registeredWithMediaUsage).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setMode_autoWithNonMediaUsageDuringDelay_cancelsNotification() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    advanceMainLooperByMs(20);
    setAudioAttributes(player, C.USAGE_ALARM);
    advanceMainLooperByMs(50);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setMode_autoWithGetAudioAttributesUnavailable_registersUntilAvailable() {
    TestPlayer player = new TestPlayer();
    Player.Commands commandsWithAudioAttributes = player.getAvailableCommands();
    Player.Commands commandsWithoutAudioAttributes =
        commandsWithAudioAttributes.buildUpon().remove(Player.COMMAND_GET_AUDIO_ATTRIBUTES).build();
    player.setState(
        player
            .buildUponState()
            .setAvailableCommands(commandsWithoutAudioAttributes)
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_ALARM).build())
            .build());
    // TODO(b/598504043): Replace with SimpleBasePlayer.setThrowWhenCommandUnavailable once
    // supported for COMMAND_GET_* getters.
    Player guardedPlayer =
        new ForwardingPlayer(player) {
          @Override
          public AudioAttributes getAudioAttributes() {
            assertThat(isCommandAvailable(Player.COMMAND_GET_AUDIO_ATTRIBUTES)).isTrue();
            return super.getAudioAttributes();
          }
        };
    AudioBecomingNoisyManager manager = createPlayerManager(guardedPlayer);
    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);

    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWithoutCommand = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    player.setState(
        player.buildUponState().setAvailableCommands(commandsWithAudioAttributes).build());
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWithCommand = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    player.setState(
        player.buildUponState().setAvailableCommands(commandsWithoutAudioAttributes).build());
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterCommandRemoved = !context.activeReceivers.isEmpty();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWithoutCommand).isTrue();
    assertThat(registeredWithCommand).isFalse();
    assertThat(registeredAfterCommandRemoved).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setAutoModeEligible_falseInAutoMode_doesNotRegisterUntilTrue() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setAutoModeEligible(false);
    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    boolean registeredWhenIneligible = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.setAutoModeEligible(true);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWhenEligible = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.setAutoModeEligible(false);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterResetFalse = !context.activeReceivers.isEmpty();
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWhenIneligible).isFalse();
    assertThat(registeredWhenEligible).isTrue();
    assertThat(registeredAfterResetFalse).isFalse();
    verify(listener).onAudioBecomingNoisy();
  }

  @Test
  public void setAutoModeEligible_falseDuringDelayInAutoMode_cancelsNotification() {
    TestPlayer player = new TestPlayer();
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();

    deliverBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    advanceMainLooperByMs(20);
    manager.setAutoModeEligible(false);
    advanceMainLooperByMs(50);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    verify(listener, never()).onAudioBecomingNoisy();
  }

  @Test
  public void setMode_autoWithUsageAndEligibilityFailed_registersOnlyWhenBothMet() {
    TestPlayer player = new TestPlayer();
    setAudioAttributes(player, C.USAGE_ALARM);
    AudioBecomingNoisyManager manager = createPlayerManager(player);
    manager.setAutoModeEligible(false);
    manager.setMode(AudioBecomingNoisyManager.MODE_AUTO);
    setPlaybackState(player, /* playWhenReady= */ true, Player.STATE_READY);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredWithBothFailed = !context.activeReceivers.isEmpty();

    setAudioAttributes(player, C.USAGE_MEDIA);
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterUsageFixed = !context.activeReceivers.isEmpty();
    manager.setAutoModeEligible(true);
    ShadowLooper.idleMainLooper();
    shadowOf(backgroundThread.getLooper()).idle();
    boolean registeredAfterBothFixed = !context.activeReceivers.isEmpty();
    deliverBroadcastAndAdvanceDelay(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
    manager.release();
    shadowOf(backgroundThread.getLooper()).idle();

    assertThat(registeredWithBothFailed).isFalse();
    assertThat(registeredAfterUsageFixed).isFalse();
    assertThat(registeredAfterBothFixed).isTrue();
    verify(listener).onAudioBecomingNoisy();
  }

  @SuppressWarnings("deprecation") // Testing deprecated constructor.
  private AudioBecomingNoisyManager createDeprecatedManager() {
    return new AudioBecomingNoisyManager(
        context, backgroundThread.getLooper(), Looper.getMainLooper(), listener, Clock.DEFAULT);
  }

  private AudioBecomingNoisyManager createPlayerManager(Player player) {
    return createPlayerManager(
        player, AudioBecomingNoisyManager.MODE_DISABLED, /* initialAutoModeEligible= */ true);
  }

  private AudioBecomingNoisyManager createPlayerManager(
      Player player,
      @AudioBecomingNoisyManager.Mode int initialMode,
      boolean initialAutoModeEligible) {
    return new AudioBecomingNoisyManager(
        context,
        player,
        backgroundThread.getLooper(),
        listener,
        Clock.DEFAULT,
        initialMode,
        initialAutoModeEligible);
  }

  private AudioBecomingNoisyManager createPlayerManagerOnBackgroundThread(
      Player player,
      @AudioBecomingNoisyManager.Mode int initialMode,
      boolean initialAutoModeEligible)
      throws Exception {
    AtomicReference<@Nullable AudioBecomingNoisyManager> managerRef = new AtomicReference<>();
    AtomicReference<@Nullable Throwable> thrown = new AtomicReference<>();
    Thread initThread =
        new Thread(() -> {
          try {
            managerRef.set(createPlayerManager(player, initialMode, initialAutoModeEligible));
          } catch (Throwable t) {
            thrown.set(t);
          }
        });
    initThread.start();
    initThread.join(/* millis= */ 5000);
    assertThat(initThread.isAlive()).isFalse();
    assertThat(thrown.get()).isNull();
    return checkNotNull(managerRef.get());
  }

  private enum NonMediaAudioUsage {
    ALARM(C.USAGE_ALARM),
    ASSISTANT(C.USAGE_ASSISTANT),
    ASSISTANCE_NAVIGATION_GUIDANCE(C.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE),
    ASSISTANCE_ACCESSIBILITY(C.USAGE_ASSISTANCE_ACCESSIBILITY),
    VOICE_COMMUNICATION(C.USAGE_VOICE_COMMUNICATION),
    NOTIFICATION(C.USAGE_NOTIFICATION),
    ASSISTANCE_SONIFICATION(C.USAGE_ASSISTANCE_SONIFICATION),
    GAME(C.USAGE_GAME);

    @C.AudioUsage final int usage;

    NonMediaAudioUsage(@C.AudioUsage int usage) {
      this.usage = usage;
    }
  }

  private static void setPlaybackState(
      TestPlayer player, boolean playWhenReady, @Player.State int playbackState) {
    player.setState(
        player
            .buildUponState()
            .setPlaybackState(playbackState)
            .setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .build());
  }

  private static void setVolume(TestPlayer player, float volume) {
    player.setState(player.buildUponState().setVolume(volume).build());
  }

  private static void setAudioAttributes(TestPlayer player, @C.AudioUsage int usage) {
    player.setState(
        player
            .buildUponState()
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(usage).build())
            .build());
  }

  private static void setTracks(TestPlayer player, Tracks tracks) {
    player.setState(
        player
            .buildUponState()
            .setPlaylist(
                ImmutableList.of(
                    new SimpleBasePlayer.MediaItemData.Builder("uid").setTracks(tracks).build()))
            .build());
  }

  private static void setAudioTrackDisabled(TestPlayer player, boolean disabled) {
    player.setState(
        player
            .buildUponState()
            .setTrackSelectionParameters(
                TrackSelectionParameters.DEFAULT
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, disabled)
                    .build())
            .build());
  }

  private static Tracks createVideoOnlyTracks() {
    TrackGroup videoGroup =
        new TrackGroup(new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build());
    return new Tracks(
        ImmutableList.of(
            new Tracks.Group(
                videoGroup,
                /* adaptiveSupported= */ false,
                new int[] {C.FORMAT_HANDLED},
                new boolean[] {true})));
  }

  private static Tracks createVideoAndAudioTracks(
      boolean audioSelected, @C.FormatSupport int audioFormatSupport) {
    TrackGroup videoGroup =
        new TrackGroup(new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build());
    TrackGroup audioGroup =
        new TrackGroup(new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build());
    return new Tracks(
        ImmutableList.of(
            new Tracks.Group(
                videoGroup,
                /* adaptiveSupported= */ false,
                new int[] {C.FORMAT_HANDLED},
                new boolean[] {true}),
            new Tracks.Group(
                audioGroup,
                /* adaptiveSupported= */ false,
                new int[] {audioFormatSupport},
                new boolean[] {audioSelected})));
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

  private void deliverBroadcastAndAdvanceDelay(String action) {
    deliverBroadcast(action);
    advanceMainLooperByMs(50);
  }

  private static void advanceMainLooperByMs(long delayMs) {
    ShadowSystemClock.advanceBy(Duration.ofMillis(delayMs));
    ShadowLooper.idleMainLooper();
  }

  private static final class TestPlayer extends SimpleBasePlayer {

    private State state;

    private TestPlayer() {
      super(Looper.getMainLooper(), Clock.DEFAULT);
      state =
          new State.Builder()
              .setAvailableCommands(
                  new Commands.Builder()
                      .addAll(
                          Player.COMMAND_GET_TIMELINE,
                          Player.COMMAND_GET_VOLUME,
                          Player.COMMAND_GET_TRACKS,
                          Player.COMMAND_GET_AUDIO_ATTRIBUTES)
                      .build())
              .setPlaylist(
                  ImmutableList.of(new SimpleBasePlayer.MediaItemData.Builder("uid").build()))
              .build();
      invalidateState();
    }

    private void setState(State state) {
      this.state = state;
      invalidateState();
      ShadowLooper.idleMainLooper();
    }

    private void setStateInline(State state) {
      this.state = state;
      invalidateState();
    }

    private State.Builder buildUponState() {
      return state.buildUpon();
    }

    @Override
    protected State getState() {
      return state;
    }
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
