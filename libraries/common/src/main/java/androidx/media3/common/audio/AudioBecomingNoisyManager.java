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
package androidx.media3.common.audio;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.Looper;
import androidx.annotation.GuardedBy;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.UnstableApi;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;

/**
 * Utility class to detect when audio is becoming noisy.
 *
 * <p>The class must be used from a single thread. This can be the main thread as all blocking
 * operations are internally handled on the background {@link Looper} thread provided in the
 * constructor.
 */
@UnstableApi
public final class AudioBecomingNoisyManager {

  private static final String TAG = "AudioBecomingNoisyMgr";
  private static final String THREAD_NAME = "ExoPlayer:AudioBecomingNoisyManager";
  private static final int UNREACTIVE_BACKGROUND_HANDLER_UNREGISTER_DELAY_MS = 1000;

  private final AudioBecomingNoisyManagerInternal managerInternal;
  private final HandlerWrapper backgroundHandler;
  private final HandlerWrapper mainHandler;
  private final HandlerWrapper eventHandler;

  private boolean isEnabled;
  private @Nullable AtomicBoolean pendingEmergencyUnregister;

  /** Listener for becoming noisy events. */
  public interface Listener {
    /** Called when audio is becoming noisy. */
    void onAudioBecomingNoisy();
  }

  /**
   * Creates the audio becoming noisy manager.
   *
   * @param context A {@link Context}.
   * @param backgroundLooper A background {link Looper}.
   * @param eventLooper The event listener {@link Looper}.
   * @param listener The {@link Listener}
   * @param clock The {@link Clock} to schedule handler messages.
   */
  public AudioBecomingNoisyManager(
      Context context,
      Looper backgroundLooper,
      Looper eventLooper,
      Listener listener,
      Clock clock) {
    this.eventHandler = clock.createHandler(eventLooper, /* callback= */ null);
    AudioBecomingNoisyReceiver receiver = new AudioBecomingNoisyReceiver(listener);
    this.managerInternal =
        new AudioBecomingNoisyManagerInternal(context.getApplicationContext(), receiver);
    this.backgroundHandler = clock.createHandler(backgroundLooper, /* callback= */ null);
    this.mainHandler = clock.createHandler(Looper.getMainLooper(), /* callback= */ null);
  }

  /**
   * Enables the {@link AudioBecomingNoisyManager} which calls {@link
   * Listener#onAudioBecomingNoisy()} upon receiving an intent of {@link
   * AudioManager#ACTION_AUDIO_BECOMING_NOISY}.
   *
   * @param enabled True if the listener should be notified when audio is becoming noisy.
   */
  public void setEnabled(boolean enabled) {
    if (enabled == isEnabled) {
      return;
    }
    isEnabled = enabled;
    backgroundHandler.removeCallbacksAndMessages(/* token= */ null);
    eventHandler.removeCallbacksAndMessages(/* token= */ null);
    if (enabled) {
      if (pendingEmergencyUnregister != null) {
        pendingEmergencyUnregister.set(false);
        pendingEmergencyUnregister = null;
        mainHandler.removeCallbacksAndMessages(/* token= */ null);
      }
      backgroundHandler.post(() -> managerInternal.updateReceiverRegistration(/* enabled= */ true));
    } else {
      // When unregistering, add an emergency safeguard on the main thread in case the background
      // handler thread is unresponsive.
      AtomicBoolean emergencyUnregisterNeeded = new AtomicBoolean(true);
      pendingEmergencyUnregister = emergencyUnregisterNeeded;
      Runnable emergencyUnregisterRunnable =
          () -> managerInternal.forceUnregisterReceiver(emergencyUnregisterNeeded);
      mainHandler.postDelayed(
          emergencyUnregisterRunnable, UNREACTIVE_BACKGROUND_HANDLER_UNREGISTER_DELAY_MS);
      backgroundHandler.post(() -> {
        emergencyUnregisterNeeded.set(false);
        mainHandler.removeCallbacks(emergencyUnregisterRunnable);
        managerInternal.updateReceiverRegistration(/* enabled= */ false);
      });
    }
  }

  /**
   * Internal receiver registration state, accessed from the background Looper, main Looper, and
   * emergency unregister thread.
   */
  private static final class AudioBecomingNoisyManagerInternal {

    private final Context applicationContext;
    private final BroadcastReceiver receiver;

    @GuardedBy("this")
    private boolean isReceiverRegistered;

    private AudioBecomingNoisyManagerInternal(
        Context applicationContext, BroadcastReceiver receiver) {
      this.applicationContext = applicationContext;
      this.receiver = receiver;
    }

    @SuppressLint("UnprotectedReceiver") // Protected system broadcasts must not specify protection.
    private synchronized void updateReceiverRegistration(boolean enabled) {
      if (enabled == isReceiverRegistered) {
        return;
      }
      if (enabled) {
        try {
          applicationContext.registerReceiver(
              receiver, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
          isReceiverRegistered = true;
        } catch (RuntimeException e) {
          Log.w(TAG, "Error registering becoming noisy receiver", e);
        }
      } else {
        try {
          applicationContext.unregisterReceiver(receiver);
        } catch (RuntimeException e) {
          Log.w(TAG, "Error unregistering becoming noisy receiver", e);
        }
        isReceiverRegistered = false;
      }
    }

    private void forceUnregisterReceiver(AtomicBoolean shouldForceUnregister) {
      if (shouldForceUnregister.get()) {
        new Thread(() -> forceUnregisterReceiverInternal(shouldForceUnregister), THREAD_NAME)
            .start();
      }
    }

    private synchronized void forceUnregisterReceiverInternal(AtomicBoolean shouldForceUnregister) {
      if (shouldForceUnregister.get()) {
        updateReceiverRegistration(/* enabled= */ false);
      }
    }
  }

  private final class AudioBecomingNoisyReceiver extends BroadcastReceiver {
    private final Listener listener;

    private AudioBecomingNoisyReceiver(Listener listener) {
      this.listener = listener;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
      if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
        eventHandler.post(this::callListenerIfEnabled);
      }
    }

    private void callListenerIfEnabled() {
      if (isEnabled) {
        listener.onAudioBecomingNoisy();
      }
    }
  }
}
