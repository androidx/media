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
import static java.lang.annotation.ElementType.TYPE_USE;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.Looper;
import androidx.annotation.GuardedBy;
import androidx.annotation.IntDef;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.UnstableApi;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;

/**
 * Utility class to detect when audio is becoming noisy.
 *
 * <p>The constructor accepting a {@link Player} may be called on any thread before the player is
 * used, provided there is a happens-before relationship between construction and any subsequent use
 * of this manager or the player on {@link Player#getApplicationLooper()}. All other methods must be
 * called on the thread associated with {@link Player#getApplicationLooper()} (or {@code
 * eventLooper} when using the deprecated constructor). This can be the main thread as all blocking
 * operations are internally handled on the background {@link Looper} thread provided in the
 * constructor.
 */
@UnstableApi
public final class AudioBecomingNoisyManager {

  /**
   * Modes for handling audio becoming noisy events. One of {@link #MODE_DISABLED}, {@link
   * #MODE_ENABLED}, or {@link #MODE_AUTO}.
   */
  @Documented
  @Retention(RetentionPolicy.SOURCE)
  @Target(TYPE_USE)
  @IntDef({MODE_DISABLED, MODE_ENABLED, MODE_AUTO})
  public @interface Mode {}

  /** Never notifies the listener when audio is becoming noisy. */
  public static final int MODE_DISABLED = 0;

  /**
   * Always notifies the listener when audio is becoming noisy during active audible playback,
   * regardless of audio attributes or {@link #setAutoModeEligible(boolean)}.
   *
   * <p>Use this mode when becoming noisy handling is explicitly requested. When constructed with a
   * {@link Player}, notifications are still limited to active audible playback (playing or
   * buffering with non-zero volume and an enabled, selected audio track).
   */
  public static final int MODE_ENABLED = 1;

  /**
   * Automatically notifies the listener when audio is becoming noisy during active audible playback
   * only when additional default-safe heuristics indicate media-style output.
   *
   * <p>Use this mode for default-on handling where unexpected pauses should be avoided for
   * non-media audio usages or ineligible outputs. In addition to the active audible playback checks
   * applied in {@link #MODE_ENABLED}, notifications require {@link #setAutoModeEligible(boolean)}
   * to be {@code true} and, when constructed with a {@link Player}, the player's audio usage to be
   * {@link C#USAGE_MEDIA} or {@link C#USAGE_UNKNOWN}.
   */
  public static final int MODE_AUTO = 2;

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

  private @Mode int mode;
  private boolean isReceiverEnabled;
  private boolean hasSelectedAudioTrack;
  private boolean isAutoModeEligible;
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
   * @deprecated Use {@link #AudioBecomingNoisyManager(Context, Player, Looper, Listener, Clock,
   *     int, boolean)} instead.
   */
  @Deprecated
  public AudioBecomingNoisyManager(
      Context context,
      Looper backgroundLooper,
      Looper eventLooper,
      Listener listener,
      Clock clock) {
    this(
        context,
        /* player= */ null,
        backgroundLooper,
        eventLooper,
        listener,
        clock,
        MODE_DISABLED,
        /* initialAutoModeEligible= */ true);
  }

  /**
   * Creates the audio becoming noisy manager observing a {@link Player}.
   *
   * <p>The manager registers a {@link Player.Listener} on {@code player} and only registers for and
   * delivers becoming noisy events while playback is active. Call {@link #release()} when the
   * manager is no longer needed.
   *
   * <p>This constructor may be called on any thread before {@code player} is used, provided there
   * is a happens-before relationship between construction and any subsequent use of this manager or
   * {@code player} on {@link Player#getApplicationLooper()}.
   *
   * @param context A {@link Context}.
   * @param player The {@link Player} to observe. All methods on this manager must be called on the
   *     thread associated with {@link Player#getApplicationLooper()}.
   * @param backgroundLooper A background {@link Looper} for broadcast receiver registration.
   * @param listener The {@link Listener} to notify on {@link Player#getApplicationLooper()} when
   *     audio is becoming noisy.
   * @param clock The {@link Clock} to schedule handler messages.
   * @param initialMode The initial {@link Mode}.
   * @param initialAutoModeEligible The initial eligibility for {@link #MODE_AUTO}.
   */
  public AudioBecomingNoisyManager(
      Context context,
      Player player,
      Looper backgroundLooper,
      Listener listener,
      Clock clock,
      @Mode int initialMode,
      boolean initialAutoModeEligible) {
    this(
        context,
        checkNotNull(player),
        backgroundLooper,
        player.getApplicationLooper(),
        listener,
        clock,
        initialMode,
        initialAutoModeEligible);
  }

  @SuppressWarnings({
    "method.invocation.invalid", // Using inner listener and helpers after all fields are set.
    "methodref.receiver.bound.invalid" // Posting updateReceiverEnabled after all fields are set.
  })
  private AudioBecomingNoisyManager(
      Context context,
      @Nullable Player player,
      Looper backgroundLooper,
      Looper eventLooper,
      Listener listener,
      Clock clock,
      @Mode int initialMode,
      boolean initialAutoModeEligible) {
    this.eventHandler = clock.createHandler(eventLooper, /* callback= */ null);
    AudioBecomingNoisyReceiver receiver = new AudioBecomingNoisyReceiver(listener);
    this.managerInternal =
        new AudioBecomingNoisyManagerInternal(context.getApplicationContext(), receiver);
    this.backgroundHandler = clock.createHandler(backgroundLooper, /* callback= */ null);
    this.mainHandler = clock.createHandler(Looper.getMainLooper(), /* callback= */ null);
    this.player = player;
    this.mode = initialMode;
    this.hasSelectedAudioTrack = true;
    this.isAutoModeEligible = initialAutoModeEligible;
    if (player != null) {
      this.playerListener = new PlayerListener();
      player.addListener(playerListener);
      if (!isHandlingDisabled()) {
        if (!Flags.isEnabled(Flags.FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING)) {
          setReceiverEnabled(true);
        } else {
          // Post to eventHandler rather than querying player synchronously, as the constructor may
          // be called before the player can be accessed on its application looper.
          eventHandler.post(this::updateReceiverEnabled);
        }
      }
    } else {
      this.playerListener = null;
    }
  }

  /**
   * Enables or disables the manager, equivalent to calling {@link #setMode(int)} with {@link
   * #MODE_ENABLED} or {@link #MODE_DISABLED}.
   *
   * @param enabled True if the listener should be notified when audio is becoming noisy.
   */
  public void setEnabled(boolean enabled) {
    setMode(enabled ? MODE_ENABLED : MODE_DISABLED);
  }

  /**
   * Sets the {@link Mode} controlling how the manager handles {@link
   * AudioManager#ACTION_AUDIO_BECOMING_NOISY} events and notifies {@link
   * Listener#onAudioBecomingNoisy()}.
   *
   * <p>When constructed with a {@link Player}, {@link #MODE_ENABLED} and {@link #MODE_AUTO} differ
   * in two tiers of gating:
   *
   * <ul>
   *   <li><b>Active audible playback (both {@link #MODE_ENABLED} and {@link #MODE_AUTO}):</b> the
   *       broadcast receiver is only registered and the listener is only notified while the player
   *       is in {@link Player#STATE_READY} or {@link Player#STATE_BUFFERING} with {@link
   *       Player#getPlayWhenReady()} equal to {@code true}, {@link Player#getVolume()} is greater
   *       than {@code 0}, audio is not disabled in {@link
   *       TrackSelectionParameters#disabledTrackTypes}, and an audio track is selected (assuming
   *       audio is present initially before tracks load, and carrying over the previous audio track
   *       state across {@link Tracks#EMPTY} transitions).
   *   <li><b>Default-safe usage and output heuristics ({@link #MODE_AUTO} only):</b> broadcast
   *       receiver registration and notifications additionally require {@link
   *       #setAutoModeEligible(boolean)} to be {@code true} and, when constructed with a {@link
   *       Player}, {@link Player#getAudioAttributes()} usage to be {@link C#USAGE_MEDIA} or {@link
   *       C#USAGE_UNKNOWN}.
   * </ul>
   *
   * @param mode The {@link Mode}.
   */
  public void setMode(@Mode int mode) {
    if (released || mode == this.mode) {
      return;
    }
    this.mode = mode;
    updateReceiverEnabled();
  }

  /**
   * Sets whether the caller is eligible for automatic becoming noisy handling in {@link
   * #MODE_AUTO}.
   *
   * <p>Only takes effect in {@link #MODE_AUTO}; values set in {@link #MODE_ENABLED} or {@link
   * #MODE_DISABLED} are retained and applied if the mode changes to {@link #MODE_AUTO}. Callers can
   * use this to suppress automatic handling based on player-specific output or routing state not
   * exposed on {@link Player} (such as non-audible audio pipelines, non-default virtual devices, or
   * preferred built-in audio devices).
   *
   * @param autoModeEligible Whether automatic becoming noisy handling is eligible.
   */
  public void setAutoModeEligible(boolean autoModeEligible) {
    if (released || autoModeEligible == isAutoModeEligible) {
      return;
    }
    isAutoModeEligible = autoModeEligible;
    if (mode == MODE_AUTO) {
      updateReceiverEnabled();
    }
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
    mode = MODE_DISABLED;
    if (player != null && playerListener != null) {
      player.removeListener(playerListener);
    }
    eventHandler.removeCallbacksAndMessages(/* token= */ null);
    setReceiverEnabled(false);
  }

  private boolean isHandlingDisabled() {
    return mode == MODE_DISABLED
        || (mode == MODE_AUTO
            && (!isAutoModeEligible
                || !Flags.isEnabled(Flags.FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING)));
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
    if (isHandlingDisabled()) {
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
        && hasSelectedAudioTrack
        && (mode != MODE_AUTO || hasEligibleAudioAttributes(player));
  }

  private static boolean hasEligibleAudioAttributes(Player player) {
    if (!player.isCommandAvailable(Player.COMMAND_GET_AUDIO_ATTRIBUTES)) {
      return true;
    }
    @C.AudioUsage int usage = player.getAudioAttributes().usage;
    return usage == C.USAGE_MEDIA || usage == C.USAGE_UNKNOWN;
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
          Player.EVENT_AUDIO_ATTRIBUTES_CHANGED,
          Player.EVENT_TRACKS_CHANGED,
          Player.EVENT_TRACK_SELECTION_PARAMETERS_CHANGED,
          Player.EVENT_AVAILABLE_COMMANDS_CHANGED)) {
        updateReceiverEnabled();
      }
    }
  }
}
