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

import static com.google.common.base.Preconditions.checkNotNull;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.Looper;
import androidx.annotation.GuardedBy;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.UnstableApi;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;

/**
 * Utility class to detect when audio is becoming noisy.
 *
 * <p>The constructor and an initial {@link #setEnabled(boolean)} call may be made on any thread
 * before the player is used; all subsequent calls must be made on the thread associated with {@link
 * Player#getApplicationLooper()}. This can be the main thread as all blocking operations are
 * internally handled on the background {@link Looper} thread provided in the constructor.
 */
@UnstableApi
public final class AudioBecomingNoisyManager {

  private static final String TAG = "AudioBecomingNoisyMgr";
  private static final String THREAD_NAME = "ExoPlayer:AudioBecomingNoisyManager";
  private static final int UNREACTIVE_BACKGROUND_HANDLER_UNREGISTER_DELAY_MS = 1000;

  // Delay before notifying the listener to avoid races with rapid player state transitions and
  // give custom app handling a chance to run first. Safe against speaker bleed because Android
  // delays rerouting audio to device speakers by a full second.
  private static final int BECOMING_NOISY_DELAY_MS = 50;

  private final AudioBecomingNoisyManagerInternal managerInternal;
  private final HandlerWrapper backgroundHandler;
  private final HandlerWrapper mainHandler;
  private final HandlerWrapper eventHandler;
  private final @Nullable Player player;
  private final Player.@Nullable Listener playerListener;

  private boolean isEnabled;
  private boolean isReceiverEnabled;
  private boolean hasSelectedAudioTrack;
  private boolean released;
  private @Nullable AtomicBoolean pendingEmergencyUnregister;

  /** Listener for becoming noisy events. */
  public interface Listener {
    /** Called when audio is becoming noisy. */
    void onAudioBecomingNoisy();
  }

  /**
   * Creates the audio becoming noisy manager without observing a {@link Player}.
   *
   * @param context A {@link Context}.
   * @param backgroundLooper A background {@link Looper}.
   * @param eventLooper The {@link Looper} on which the {@link Listener} is called and on which
   *     methods of this class must be called.
   * @param listener The {@link Listener}.
   * @param clock The {@link Clock} to schedule handler messages.
   * @deprecated Use {@link #AudioBecomingNoisyManager(Context, Player, Looper, Listener, Clock)}
   *     instead.
   */
  @Deprecated
  public AudioBecomingNoisyManager(
      Context context,
      Looper backgroundLooper,
      Looper eventLooper,
      Listener listener,
      Clock clock) {
    this(context, /* player= */ null, backgroundLooper, eventLooper, listener, clock);
  }

  /**
   * Creates the audio becoming noisy manager observing a {@link Player}.
   *
   * <p>The manager registers a {@link Player.Listener} on {@code player} and only registers for and
   * delivers becoming noisy events while playback is active. Call {@link #release()} when the
   * manager is no longer needed.
   *
   * @param context A {@link Context}.
   * @param player The {@link Player} to observe. After construction and any initial {@link
   *     #setEnabled(boolean)} call, all methods must be called on the thread associated with {@link
   *     Player#getApplicationLooper()}.
   * @param backgroundLooper A background {@link Looper} for broadcast receiver registration.
   * @param listener The {@link Listener} to notify on {@link Player#getApplicationLooper()} when
   *     audio is becoming noisy.
   * @param clock The {@link Clock} to schedule handler messages.
   */
  public AudioBecomingNoisyManager(
      Context context, Player player, Looper backgroundLooper, Listener listener, Clock clock) {
    this(
        context,
        checkNotNull(player),
        backgroundLooper,
        player.getApplicationLooper(),
        listener,
        clock);
  }

  @SuppressWarnings("method.invocation.invalid") // Using inner listener after all fields are set.
  private AudioBecomingNoisyManager(
      Context context,
      @Nullable Player player,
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
    this.player = player;
    this.hasSelectedAudioTrack = true;
    if (player != null) {
      this.playerListener = new PlayerListener();
      player.addListener(playerListener);
    } else {
      this.playerListener = null;
    }
  }

  /**
   * Enables the {@link AudioBecomingNoisyManager} which calls {@link
   * Listener#onAudioBecomingNoisy()} upon receiving an intent of {@link
   * AudioManager#ACTION_AUDIO_BECOMING_NOISY}.
   *
   * <p>When constructed with a {@link Player}, the broadcast receiver is only registered and the
   * listener is only notified while {@code enabled} is {@code true}, the player is in {@link
   * Player#STATE_READY} or {@link Player#STATE_BUFFERING} with {@link Player#getPlayWhenReady()}
   * equal to {@code true}, {@link Player#getVolume()} is greater than {@code 0}, audio is not
   * disabled in {@link TrackSelectionParameters#disabledTrackTypes}, and an audio track is selected
   * (assuming audio is present initially before tracks load, and carrying over the previous audio
   * track state across {@link Tracks#EMPTY} transitions).
   *
   * @param enabled True if the listener should be notified when audio is becoming noisy.
   */
  public void setEnabled(boolean enabled) {
    if (released || enabled == isEnabled) {
      return;
    }
    isEnabled = enabled;
    if (!enabled
        || player == null
        || !Flags.isEnabled(Flags.FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING)) {
      setReceiverEnabled(enabled);
      return;
    }
    // Post to eventHandler rather than querying player synchronously, as setEnabled may be called
    // during player construction from any thread before the player can be accessed on its
    // application looper.
    eventHandler.post(this::updateReceiverEnabled);
  }

  /**
   * Releases the manager, removing any registered {@link Player.Listener} and unregistering any
   * active broadcast receiver.
   */
  public void release() {
    if (released) {
      return;
    }
    released = true;
    isEnabled = false;
    if (player != null && playerListener != null) {
      player.removeListener(playerListener);
    }
    eventHandler.removeCallbacksAndMessages(/* token= */ null);
    setReceiverEnabled(false);
  }

  private void updateSelectedAudioTrack() {
    if (player == null) {
      return;
    }
    if (!player.isCommandAvailable(Player.COMMAND_GET_TRACKS)) {
      hasSelectedAudioTrack = true;
      return;
    }
    Tracks tracks = player.getCurrentTracks();
    if (tracks.isEmpty()) {
      return;
    }
    if (!Flags.isEnabled(Flags.FLAG_KEEP_TRACKS_SELECTED_DURING_SCRUBBING)) {
      boolean isScrubbing =
          player.getPlaybackSuppressionReason() == Player.PLAYBACK_SUPPRESSION_REASON_SCRUBBING;
      if (isScrubbing
          && !tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
          && tracks.isTypeSupported(C.TRACK_TYPE_AUDIO, /* allowExceedsCapabilities= */ true)) {
        // Preserve the pre-scrubbing audio track state while scrubbing temporarily disables audio.
        return;
      }
    }
    hasSelectedAudioTrack = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO);
  }

  private void updateReceiverEnabled() {
    if (released) {
      return;
    }
    setReceiverEnabled(shouldEnableReceiver());
  }

  private boolean shouldEnableReceiver() {
    if (!isEnabled) {
      return false;
    }
    if (player == null
        || !Flags.isEnabled(Flags.FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING)) {
      return true;
    }
    @Player.State int playbackState = player.getPlaybackState();
    return player.getPlayWhenReady()
        && (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING)
        && (!player.isCommandAvailable(Player.COMMAND_GET_VOLUME) || player.getVolume() > 0f)
        && !player.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO)
        && hasSelectedAudioTrack;
  }

  private void setReceiverEnabled(boolean enabled) {
    if (enabled == isReceiverEnabled) {
      return;
    }
    isReceiverEnabled = enabled;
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
    private final Runnable callListenerIfEnabledRunnable;

    private AudioBecomingNoisyReceiver(Listener listener) {
      this.callListenerIfEnabledRunnable =
          () -> {
            if (isReceiverEnabled) {
              listener.onAudioBecomingNoisy();
            }
          };
    }

    @Override
    public void onReceive(Context context, Intent intent) {
      if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
        if (player != null
            && Flags.isEnabled(Flags.FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING)) {
          eventHandler.removeCallbacks(callListenerIfEnabledRunnable);
          eventHandler.postDelayed(callListenerIfEnabledRunnable, BECOMING_NOISY_DELAY_MS);
        } else {
          eventHandler.post(callListenerIfEnabledRunnable);
        }
      }
    }
  }

  private final class PlayerListener implements Player.Listener {

    @Override
    public void onEvents(Player player, Player.Events events) {
      if (released) {
        return;
      }
      if (events.containsAny(
          Player.EVENT_TRACKS_CHANGED, Player.EVENT_AVAILABLE_COMMANDS_CHANGED)) {
        updateSelectedAudioTrack();
      }
      if (events.containsAny(
          Player.EVENT_PLAYBACK_STATE_CHANGED,
          Player.EVENT_PLAY_WHEN_READY_CHANGED,
          Player.EVENT_VOLUME_CHANGED,
          Player.EVENT_TRACKS_CHANGED,
          Player.EVENT_TRACK_SELECTION_PARAMETERS_CHANGED,
          Player.EVENT_AVAILABLE_COMMANDS_CHANGED)) {
        updateReceiverEnabled();
      }
    }
  }
}
