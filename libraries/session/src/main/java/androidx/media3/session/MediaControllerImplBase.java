/*
 * Copyright 2019 The Android Open Source Project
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
package androidx.media3.session;

import static android.os.Build.VERSION.SDK_INT;
import static androidx.media3.common.Player.DISCONTINUITY_REASON_AUTO_TRANSITION;
import static androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK;
import static androidx.media3.common.Player.MEDIA_ITEM_TRANSITION_REASON_AUTO;
import static androidx.media3.common.Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT;
import static androidx.media3.common.Player.MEDIA_ITEM_TRANSITION_REASON_SEEK;
import static androidx.media3.common.Player.REPEAT_MODE_OFF;
import static androidx.media3.common.Player.REPEAT_MODE_ONE;
import static androidx.media3.common.util.Util.usToMs;
import static androidx.media3.session.MediaUtils.calculateBufferedPercentage;
import static androidx.media3.session.MediaUtils.mergePlayerInfo;
import static androidx.media3.session.SessionError.ERROR_PERMISSION_DENIED;
import static androidx.media3.session.SessionError.ERROR_SESSION_DISCONNECTED;
import static androidx.media3.session.SessionError.ERROR_UNKNOWN;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkElementIndex;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static java.lang.Math.max;
import static java.lang.Math.min;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.media.session.MediaSession;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import androidx.collection.ArraySet;
import androidx.media3.common.AdPlaybackState;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.BundleListRetriever;
import androidx.media3.common.C;
import androidx.media3.common.DeviceInfo;
import androidx.media3.common.IllegalSeekPositionException;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.Player.Commands;
import androidx.media3.common.Player.Events;
import androidx.media3.common.Player.Listener;
import androidx.media3.common.Player.PositionInfo;
import androidx.media3.common.Rating;
import androidx.media3.common.Timeline;
import androidx.media3.common.Timeline.Period;
import androidx.media3.common.Timeline.RemotableTimeline;
import androidx.media3.common.Timeline.Window;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.CueGroup;
import androidx.media3.common.util.BackgroundExecutor;
import androidx.media3.common.util.BundleCollectionUtil;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.Consumer;
import androidx.media3.common.util.ListenerSet;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.Size;
import androidx.media3.common.util.Util;
import androidx.media3.session.MediaController.MediaControllerImpl;
import androidx.media3.session.MediaController.ProgressListener;
import androidx.media3.session.PlayerInfo.BundlingExclusions;
import androidx.media3.session.legacy.MediaBrowserCompat;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import org.checkerframework.checker.initialization.qual.UnderInitialization;
import org.jspecify.annotations.Nullable;

// TODO: b/138091975 - Don't ignore future return values if feasible.
// TODO: b/78934030 - Add missing nullness checks to this class.
@SuppressWarnings({"FutureReturnValueIgnored", "nullness"})
/* package */ class MediaControllerImplBase implements MediaControllerImpl {

  public static final String TAG = "MCImplBase";

  private static final long RELEASE_TIMEOUT_MS = 30_000;

  private final MediaController instance;
  protected final SequencedFutureManager sequencedFutureManager;
  protected final MediaControllerStub controllerStub;

  private final Context context;
  private final SessionToken token;
  private final Bundle connectionHints;
  private final IBinder.DeathRecipient deathRecipient;
  private final SurfaceCallback surfaceCallback;
  private final ListenerSet<Listener> listeners;
  private final FlushCommandQueueHandler flushCommandQueueHandler;
  private final ArraySet<Integer> pendingMaskingSequencedFutureNumbers;
  private final SparseArray<ProgressListener> pendingCustomActionProgressListeners;
  private final Handler fallbackPlaybackInfoUpdateHandler;
  private final boolean allowDeviceVolumeCommandsForLocalPlayback;

  private @Nullable SessionToken connectedToken;
  private @Nullable SessionServiceConnection serviceConnection;
  private boolean released;
  private PlayerInfo playerInfo;
  private @Nullable PendingIntent sessionActivity;
  private ImmutableList<CommandButton> customLayoutOriginal;
  private ImmutableList<CommandButton> mediaButtonPreferencesOriginal;
  private ImmutableList<CommandButton> resolvedMediaButtonPreferences;
  private ImmutableList<CommandButton> resolvedCustomLayout;
  private ImmutableMap<String, CommandButton> commandButtonsForMediaItemsMap;
  private SessionCommands sessionCommands;
  private Commands playerCommandsFromSession;
  private Commands playerCommandsFromPlayer;
  private Commands intersectedPlayerCommands;
  private @Nullable Surface videoSurface;
  private @Nullable SurfaceHolder videoSurfaceHolder;
  private @Nullable TextureView videoTextureView;
  private Size surfaceSize;
  private @Nullable IMediaSession iSession;
  private android.media.session.@Nullable MediaController platformController;
  private long currentPositionMs;
  private long lastSetPlayWhenReadyCalledTimeMs;
  private @Nullable PlayerInfo pendingPlayerInfo;
  private boolean hasPendingPeriodTransitionForTracks;
  private Bundle sessionExtras;

  public MediaControllerImplBase(
      Context context,
      @UnderInitialization MediaController instance,
      SessionToken token,
      Bundle connectionHints,
      Looper applicationLooper,
      boolean allowDeviceVolumeCommandsForLocalPlayback) {
    this.allowDeviceVolumeCommandsForLocalPlayback = allowDeviceVolumeCommandsForLocalPlayback;
    // Initialize default values.
    playerInfo = PlayerInfo.DEFAULT;
    surfaceSize = Size.UNKNOWN;
    sessionCommands = SessionCommands.EMPTY;
    customLayoutOriginal = ImmutableList.of();
    mediaButtonPreferencesOriginal = ImmutableList.of();
    resolvedMediaButtonPreferences = ImmutableList.of();
    resolvedCustomLayout = ImmutableList.of();
    commandButtonsForMediaItemsMap = ImmutableMap.of();
    playerCommandsFromSession = Commands.EMPTY;
    playerCommandsFromPlayer = Commands.EMPTY;
    intersectedPlayerCommands =
        createIntersectedCommandsWithControllerOverrides(
            playerCommandsFromSession, playerCommandsFromPlayer);
    listeners =
        new ListenerSet<>(
            applicationLooper,
            Clock.DEFAULT,
            (listener, flags) -> listener.onEvents(getInstance(), new Events(flags)));
    fallbackPlaybackInfoUpdateHandler = new Handler(applicationLooper);

    // Initialize members
    this.instance = instance;
    checkNotNull(context, "context must not be null");
    checkNotNull(token, "token must not be null");
    this.context = context;
    sequencedFutureManager = new SequencedFutureManager();
    controllerStub = new MediaControllerStub(this);
    pendingMaskingSequencedFutureNumbers = new ArraySet<>();
    this.token = token;
    this.connectionHints = connectionHints;
    deathRecipient =
        () ->
            MediaControllerImplBase.this
                .getInstance()
                .runOnApplicationLooper(MediaControllerImplBase.this.getInstance()::release);
    surfaceCallback = new SurfaceCallback();
    sessionExtras = Bundle.EMPTY;

    serviceConnection =
        (this.token.getType() == SessionToken.TYPE_SESSION)
            ? null
            : new SessionServiceConnection(connectionHints);
    flushCommandQueueHandler = new FlushCommandQueueHandler(applicationLooper);
    currentPositionMs = C.TIME_UNSET;
    lastSetPlayWhenReadyCalledTimeMs = C.TIME_UNSET;
    pendingCustomActionProgressListeners = new SparseArray<>();
  }

  /* package*/ MediaController getInstance() {
    return instance;
  }

  @Override
  public void connect(@UnderInitialization MediaControllerImplBase this) {
    Consumer<Boolean> onConnectionRequested =
        connectionRequested -> {
          if (!connectionRequested) {
            getInstance().runOnApplicationLooper(getInstance()::release);
          }
        };
    if (this.token.getType() == SessionToken.TYPE_SESSION) {
      // Session
      serviceConnection = null;
      requestConnectToSession(connectionHints, onConnectionRequested);
    } else {
      serviceConnection = new SessionServiceConnection(connectionHints);
      requestConnectToService(onConnectionRequested);
    }
  }

  @Override
  public Bundle getConnectionHints() {
    return connectionHints;
  }

  @Override
  public void addListener(Listener listener) {
    listeners.add(listener);
  }

  @Override
  public void removeListener(Listener listener) {
    listeners.remove(listener);
  }

  @Override
  public void stop() {
    if (!isPlayerCommandAvailable(Player.COMMAND_STOP)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.stop(controllerStub, seq));

    playerInfo =
        playerInfo.copyWithSessionPositionInfo(
            new SessionPositionInfo(
                playerInfo.sessionPositionInfo.positionInfo,
                playerInfo.sessionPositionInfo.isPlayingAd,
                /* eventTimeMs= */ SystemClock.elapsedRealtime(),
                playerInfo.sessionPositionInfo.durationMs,
                /* bufferedPositionMs= */ playerInfo.sessionPositionInfo.positionInfo.positionMs,
                /* bufferedPercentage= */ calculateBufferedPercentage(
                    playerInfo.sessionPositionInfo.positionInfo.positionMs,
                    playerInfo.sessionPositionInfo.durationMs),
                /* totalBufferedDurationMs= */ 0,
                playerInfo.sessionPositionInfo.currentLiveOffsetMs,
                playerInfo.sessionPositionInfo.contentDurationMs,
                /* contentBufferedPositionMs= */ playerInfo
                    .sessionPositionInfo
                    .positionInfo
                    .positionMs));

    if (playerInfo.playbackState != Player.STATE_IDLE) {
      playerInfo =
          playerInfo.copyWithPlaybackState(
              Player.STATE_IDLE, /* playerError= */ playerInfo.playerError);
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_PLAYBACK_STATE_CHANGED,
          listener -> listener.onPlaybackStateChanged(Player.STATE_IDLE));
      listeners.flushEvents();
    }
  }

  @Override
  public void release() {
    // No check for COMMAND_RELEASE needed as MediaControllers can always be released.
    @Nullable IMediaSession iSession = this.iSession;
    if (released) {
      return;
    }
    released = true;
    connectedToken = null;
    fallbackPlaybackInfoUpdateHandler.removeCallbacksAndMessages(null);
    clearSurfacesAndCallbacks();
    flushCommandQueueHandler.release();
    this.iSession = null;
    if (iSession != null && iSession.asBinder().isBinderAlive()) {
      int seq = sequencedFutureManager.obtainNextSequenceNumber();
      try {
        iSession.asBinder().unlinkToDeath(deathRecipient, 0);
        iSession.release(controllerStub, seq);
      } catch (RemoteException e) {
        // No-op.
      }
    }
    listeners.release();
    sequencedFutureManager.lazyRelease(
        RELEASE_TIMEOUT_MS,
        () -> {
          if (serviceConnection != null) {
            context.unbindService(serviceConnection);
            serviceConnection = null;
          }
          controllerStub.destroy();
        });
  }

  @Override
  public @Nullable SessionToken getConnectedToken() {
    return connectedToken;
  }

  @Override
  public boolean isConnected() {
    return iSession != null;
  }

  /* package */ boolean isReleased() {
    return released;
  }

  /* @FunctionalInterface */
  private interface RemoteSessionTask {
    void run(IMediaSession iSession, int seq) throws RemoteException;
  }

  private void dispatchRemoteSessionTaskWithPlayerCommand(RemoteSessionTask task) {
    flushCommandQueueHandler.sendFlushCommandQueueMessage();
    dispatchRemoteSessionTask(iSession, task, /* addToPendingMaskingOperations= */ true);
  }

  private void dispatchRemoteSessionTaskWithPlayerCommandAndWaitForFuture(RemoteSessionTask task) {
    flushCommandQueueHandler.sendFlushCommandQueueMessage();
    ListenableFuture<SessionResult> future =
        dispatchRemoteSessionTask(iSession, task, /* addToPendingMaskingOperations= */ true);
    try {
      LegacyConversions.getFutureResult(future, /* timeoutMs= */ 3_000);
    } catch (ExecutionException e) {
      // Never happens because future.setException will not be called.
      throw new IllegalStateException(e);
    } catch (TimeoutException e) {
      if (future instanceof SequencedFutureManager.SequencedFuture) {
        int sequenceNumber =
            ((SequencedFutureManager.SequencedFuture<SessionResult>) future).getSequenceNumber();
        pendingMaskingSequencedFutureNumbers.remove(sequenceNumber);
        sequencedFutureManager.setFutureResult(sequenceNumber, new SessionResult(ERROR_UNKNOWN));
      }
      Log.w(TAG, "Synchronous command takes too long on the session side.", e);
      // TODO(b/188888693): Let developers know the failure in their code.
    }
  }

  private ListenableFuture<SessionResult> dispatchRemoteSessionTaskWithSessionCommand(
      @SessionCommand.CommandCode int commandCode, RemoteSessionTask task) {
    return dispatchRemoteSessionTaskWithSessionCommandInternal(
        commandCode, /* sessionCommand= */ null, task);
  }

  private ListenableFuture<SessionResult> dispatchRemoteSessionTaskWithSessionCommand(
      SessionCommand sessionCommand, RemoteSessionTask task) {
    return dispatchRemoteSessionTaskWithSessionCommandInternal(
        SessionCommand.COMMAND_CODE_CUSTOM, sessionCommand, task);
  }

  private ListenableFuture<SessionResult> dispatchRemoteSessionTaskWithSessionCommandInternal(
      @SessionCommand.CommandCode int commandCode,
      @Nullable SessionCommand sessionCommand,
      RemoteSessionTask task) {
    return dispatchRemoteSessionTask(
        sessionCommand != null
            ? getSessionInterfaceWithSessionCommandIfAble(sessionCommand)
            : getSessionInterfaceWithSessionCommandIfAble(commandCode),
        task,
        /* addToPendingMaskingOperations= */ false);
  }

  private ListenableFuture<SessionResult> dispatchRemoteSessionTask(
      @Nullable IMediaSession iSession,
      RemoteSessionTask task,
      boolean addToPendingMaskingOperations) {
    if (iSession != null) {
      notifyPlatformControllerAboutMedia3ChangeRequest();
      SequencedFutureManager.SequencedFuture<SessionResult> result =
          sequencedFutureManager.createSequencedFuture(
              new SessionResult(SessionResult.RESULT_INFO_SKIPPED));
      int sequenceNumber = result.getSequenceNumber();
      if (addToPendingMaskingOperations) {
        if (pendingMaskingSequencedFutureNumbers.isEmpty()) {
          // First pending operation, start masking PlayerInfo.
          pendingPlayerInfo = playerInfo;
        }
        pendingMaskingSequencedFutureNumbers.add(sequenceNumber);
      }
      try {
        task.run(iSession, sequenceNumber);
      } catch (RemoteException e) {
        Log.w(TAG, "Cannot connect to the service or the session is gone", e);
        pendingMaskingSequencedFutureNumbers.remove(sequenceNumber);
        sequencedFutureManager.setFutureResult(
            sequenceNumber, new SessionResult(ERROR_SESSION_DISCONNECTED));
      }
      return result;
    } else {
      // Don't create Future with SequencedFutureManager.
      // Otherwise session would receive discontinued sequence number, and it would make
      // future work item 'keeping call sequence when session execute commands' impossible.
      return Futures.immediateFuture(new SessionResult(ERROR_PERMISSION_DENIED));
    }
  }

  @Override
  public void play() {
    if (!isPlayerCommandAvailable(Player.COMMAND_PLAY_PAUSE)) {
      Log.w(
          TAG,
          "Calling play() omitted due to COMMAND_PLAY_PAUSE not being available. If this play"
              + " command has started the service for instance for playback resumption, this may"
              + " prevent the service from being started into the foreground.");
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.play(controllerStub, seq));

    setPlayWhenReady(/* playWhenReady= */ true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);
  }

  @Override
  public void pause() {
    if (!isPlayerCommandAvailable(Player.COMMAND_PLAY_PAUSE)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.pause(controllerStub, seq));

    setPlayWhenReady(/* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);
  }

  @Override
  public void prepare() {
    if (!isPlayerCommandAvailable(Player.COMMAND_PREPARE)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.prepare(controllerStub, seq));

    if (playerInfo.playbackState == Player.STATE_IDLE) {
      PlayerInfo newPlayerInfo =
          this.playerInfo.copyWithPlaybackState(
              this.playerInfo.timeline.isEmpty() ? Player.STATE_ENDED : Player.STATE_BUFFERING,
              /* playerError= */ null);

      updatePlayerInfo(
          newPlayerInfo,
          /* timelineChangeReason= */ null,
          /* playWhenReadyChangeReason= */ null,
          /* positionDiscontinuityReason= */ null,
          /* mediaItemTransitionReason= */ null);
    }
  }

  @Override
  public void seekToDefaultPosition() {
    if (!isPlayerCommandAvailable(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.seekToDefaultPosition(controllerStub, seq));

    seekToInternal(getCurrentMediaItemIndex(), /* positionMs= */ C.TIME_UNSET);
  }

  @Override
  public void seekToDefaultPosition(int mediaItemIndex) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM)) {
      return;
    }
    checkArgument(mediaItemIndex >= 0);

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.seekToDefaultPositionWithMediaItemIndex(controllerStub, seq, mediaItemIndex));

    seekToInternal(mediaItemIndex, /* positionMs= */ C.TIME_UNSET);
  }

  @Override
  public void seekTo(long positionMs) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.seekTo(controllerStub, seq, positionMs));

    seekToInternal(getCurrentMediaItemIndex(), positionMs);
  }

  @Override
  public void seekTo(int mediaItemIndex, long positionMs) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM)) {
      return;
    }
    checkArgument(mediaItemIndex >= 0);

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.seekToWithMediaItemIndex(controllerStub, seq, mediaItemIndex, positionMs));

    seekToInternal(mediaItemIndex, positionMs);
  }

  @Override
  public long getSeekBackIncrement() {
    return playerInfo.seekBackIncrementMs;
  }

  @Override
  public void seekBack() {
    if (!isPlayerCommandAvailable(Player.COMMAND_SEEK_BACK)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.seekBack(controllerStub, seq));

    seekToInternalByOffset(-getSeekBackIncrement());
  }

  @Override
  public long getSeekForwardIncrement() {
    return playerInfo.seekForwardIncrementMs;
  }

  @Override
  public void seekForward() {
    if (!isPlayerCommandAvailable(Player.COMMAND_SEEK_FORWARD)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.seekForward(controllerStub, seq));

    seekToInternalByOffset(getSeekForwardIncrement());
  }

  @Override
  public void setPlayWhenReady(boolean playWhenReady) {
    if (!isPlayerCommandAvailable(Player.COMMAND_PLAY_PAUSE)) {
      if (playWhenReady) {
        Log.w(
            TAG,
            "Calling play() omitted due to COMMAND_PLAY_PAUSE not being available. If this play"
                + " command has started the service for instance for playback resumption, this may"
                + " prevent the service from being started into the foreground.");
      }
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.setPlayWhenReady(controllerStub, seq, playWhenReady));

    setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);
  }

  @Override
  public boolean getPlayWhenReady() {
    return playerInfo.playWhenReady;
  }

  @Override
  @Player.PlaybackSuppressionReason
  public int getPlaybackSuppressionReason() {
    return playerInfo.playbackSuppressionReason;
  }

  @Override
  public @Nullable PlaybackException getPlayerError() {
    return playerInfo.playerError;
  }

  @Override
  @Player.State
  public int getPlaybackState() {
    return playerInfo.playbackState;
  }

  @Override
  public boolean isPlaying() {
    return playerInfo.isPlaying;
  }

  @Override
  public boolean isLoading() {
    return playerInfo.isLoading;
  }

  @Override
  public long getDuration() {
    return playerInfo.sessionPositionInfo.durationMs;
  }

  @Override
  public long getCurrentPosition() {
    currentPositionMs =
        MediaUtils.getUpdatedCurrentPositionMs(
            playerInfo,
            currentPositionMs,
            lastSetPlayWhenReadyCalledTimeMs,
            getInstance().getTimeDiffMs());
    return currentPositionMs;
  }

  @Override
  public long getBufferedPosition() {
    return playerInfo.sessionPositionInfo.bufferedPositionMs;
  }

  @Override
  public int getBufferedPercentage() {
    return playerInfo.sessionPositionInfo.bufferedPercentage;
  }

  @Override
  public long getTotalBufferedDuration() {
    return playerInfo.sessionPositionInfo.totalBufferedDurationMs;
  }

  @Override
  public long getCurrentLiveOffset() {
    return playerInfo.sessionPositionInfo.currentLiveOffsetMs;
  }

  @Override
  public long getContentDuration() {
    return playerInfo.sessionPositionInfo.contentDurationMs;
  }

  @Override
  public long getContentPosition() {
    if (!playerInfo.sessionPositionInfo.isPlayingAd) {
      return getCurrentPosition();
    }
    return playerInfo.sessionPositionInfo.positionInfo.contentPositionMs;
  }

  @Override
  public long getContentBufferedPosition() {
    return playerInfo.sessionPositionInfo.contentBufferedPositionMs;
  }

  @Override
  public boolean isPlayingAd() {
    return playerInfo.sessionPositionInfo.isPlayingAd;
  }

  @Override
  public int getCurrentAdGroupIndex() {
    return playerInfo.sessionPositionInfo.positionInfo.adGroupIndex;
  }

  @Override
  public int getCurrentAdIndexInAdGroup() {
    return playerInfo.sessionPositionInfo.positionInfo.adIndexInAdGroup;
  }

  @Override
  public void setPlaybackParameters(PlaybackParameters playbackParameters) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.setPlaybackParameters(controllerStub, seq, playbackParameters.toBundle()));

    if (!playerInfo.playbackParameters.equals(playbackParameters)) {
      playerInfo = playerInfo.copyWithPlaybackParameters(playbackParameters);

      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
          listener -> listener.onPlaybackParametersChanged(playbackParameters));
      listeners.flushEvents();
    }
  }

  @Override
  public PlaybackParameters getPlaybackParameters() {
    return playerInfo.playbackParameters;
  }

  @Override
  public void setPlaybackSpeed(float speed) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.setPlaybackSpeed(controllerStub, seq, speed));

    if (playerInfo.playbackParameters.speed != speed) {
      PlaybackParameters newPlaybackParameters = playerInfo.playbackParameters.withSpeed(speed);
      playerInfo = playerInfo.copyWithPlaybackParameters(newPlaybackParameters);

      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
          listener -> listener.onPlaybackParametersChanged(newPlaybackParameters));
      listeners.flushEvents();
    }
  }

  @Override
  public AudioAttributes getAudioAttributes() {
    return playerInfo.audioAttributes;
  }

  @Override
  public int getAudioSessionId() {
    return playerInfo.audioSessionId;
  }

  @Override
  public ListenableFuture<SessionResult> setRating(String mediaId, Rating rating) {
    return dispatchRemoteSessionTaskWithSessionCommand(
        SessionCommand.COMMAND_CODE_SESSION_SET_RATING,
        (iSession, seq) ->
            iSession.setRatingWithMediaId(controllerStub, seq, mediaId, rating.toBundle()));
  }

  @Override
  public ListenableFuture<SessionResult> setRating(Rating rating) {
    return dispatchRemoteSessionTaskWithSessionCommand(
        SessionCommand.COMMAND_CODE_SESSION_SET_RATING,
        (iSession, seq) -> iSession.setRating(controllerStub, seq, rating.toBundle()));
  }

  @Override
  public ListenableFuture<SessionResult> sendCustomCommand(SessionCommand command, Bundle args) {
    if (getSessionInterfaceVersion() >= 7) {
      // Always use the newer remote API if available. The session Callback implementation delegates
      // accordingly.
      return sendCustomCommand(command, args, /* progressListener= */ null);
    }
    return dispatchRemoteSessionTaskWithSessionCommand(
        command,
        (iSession, seq) -> iSession.onCustomCommand(controllerStub, seq, command.toBundle(), args));
  }

  @Override
  public ListenableFuture<SessionResult> sendCustomCommand(
      SessionCommand command, Bundle args, @Nullable ProgressListener progressListener) {
    if (getSessionInterfaceVersion() < 7) {
      // sendCustomCommandWithProgressListener only available with session version 8 and greater.
      return sendCustomCommand(command, args);
    }
    return dispatchRemoteSessionTaskWithSessionCommand(
        command,
        (iSession, seq) -> {
          if (progressListener != null) {
            pendingCustomActionProgressListeners.put(seq, progressListener);
          }
          iSession.onCustomCommandWithProgressUpdate(
              controllerStub,
              seq,
              command.toBundle(),
              args,
              /* progressUpdateRequested= */ progressListener != null);
        });
  }

  @Override
  public PendingIntent getSessionActivity() {
    return sessionActivity;
  }

  @Override
  public ImmutableList<CommandButton> getMediaButtonPreferences() {
    return resolvedMediaButtonPreferences;
  }

  @Override
  public ImmutableList<CommandButton> getCustomLayout() {
    return resolvedCustomLayout;
  }

  @Override
  public ImmutableList<CommandButton> getCommandButtonsForMediaItem(MediaItem mediaItem) {
    ImmutableList<String> supportedActions = mediaItem.mediaMetadata.supportedCommands;
    SessionCommands availableSessionCommands = getAvailableSessionCommands();
    ImmutableList.Builder<CommandButton> commandButtonsForMediaItem = new ImmutableList.Builder<>();
    for (int i = 0; i < supportedActions.size(); i++) {
      CommandButton commandButton = commandButtonsForMediaItemsMap.get(supportedActions.get(i));
      if (commandButton != null
          && commandButton.sessionCommand != null
          && availableSessionCommands.contains(commandButton.sessionCommand)) {
        commandButtonsForMediaItem.add(commandButton);
      }
    }
    return commandButtonsForMediaItem.build();
  }

  @Override
  public Bundle getSessionExtras() {
    return sessionExtras;
  }

  @Override
  public Timeline getCurrentTimeline() {
    return playerInfo.timeline;
  }

  @Override
  public void setMediaItem(MediaItem mediaItem) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_MEDIA_ITEM)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.setMediaItem(
            controllerStub,
            seq,
            mediaItem.toBundleIncludeLocalConfiguration(getSessionInterfaceVersion())));

    setMediaItemsInternal(
        Collections.singletonList(mediaItem),
        /* startIndex= */ C.INDEX_UNSET,
        /* startPositionMs= */ C.TIME_UNSET,
        /* resetToDefaultPosition= */ true);
  }

  @Override
  public void setMediaItem(MediaItem mediaItem, long startPositionMs) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_MEDIA_ITEM)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.setMediaItemWithStartPosition(
            controllerStub,
            seq,
            mediaItem.toBundleIncludeLocalConfiguration(getSessionInterfaceVersion()),
            startPositionMs));

    setMediaItemsInternal(
        Collections.singletonList(mediaItem),
        /* startIndex= */ C.INDEX_UNSET,
        /* startPositionMs= */ startPositionMs,
        /* resetToDefaultPosition= */ false);
  }

  @Override
  public void setMediaItem(MediaItem mediaItem, boolean resetPosition) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_MEDIA_ITEM)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.setMediaItemWithResetPosition(
            controllerStub,
            seq,
            mediaItem.toBundleIncludeLocalConfiguration(getSessionInterfaceVersion()),
            resetPosition));

    setMediaItemsInternal(
        Collections.singletonList(mediaItem),
        /* startIndex= */ C.INDEX_UNSET,
        /* startPositionMs= */ C.TIME_UNSET,
        /* resetToDefaultPosition= */ resetPosition);
  }

  @Override
  public void setMediaItems(List<MediaItem> mediaItems) {
    if (!isPlayerCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.setMediaItems(
            controllerStub,
            seq,
            new BundleListRetriever(
                BundleCollectionUtil.toBundleList(
                    mediaItems,
                    item ->
                        item.toBundleIncludeLocalConfiguration(getSessionInterfaceVersion())))));

    setMediaItemsInternal(
        mediaItems,
        /* startIndex= */ C.INDEX_UNSET,
        /* startPositionMs= */ C.TIME_UNSET,
        /* resetToDefaultPosition= */ true);
  }

  @Override
  public void setMediaItems(List<MediaItem> mediaItems, boolean resetPosition) {
    if (!isPlayerCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.setMediaItemsWithResetPosition(
            controllerStub,
            seq,
            new BundleListRetriever(
                BundleCollectionUtil.toBundleList(
                    mediaItems,
                    item -> item.toBundleIncludeLocalConfiguration(getSessionInterfaceVersion()))),
            resetPosition));

    setMediaItemsInternal(
        mediaItems,
        /* startIndex= */ C.INDEX_UNSET,
        /* startPositionMs= */ C.TIME_UNSET,
        /* resetToDefaultPosition= */ resetPosition);
  }

  @Override
  public void setMediaItems(List<MediaItem> mediaItems, int startIndex, long startPositionMs) {
    if (!isPlayerCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.setMediaItemsWithStartIndex(
            controllerStub,
            seq,
            new BundleListRetriever(
                BundleCollectionUtil.toBundleList(
                    mediaItems,
                    item -> item.toBundleIncludeLocalConfiguration(getSessionInterfaceVersion()))),
            startIndex,
            startPositionMs));

    setMediaItemsInternal(
        mediaItems, startIndex, startPositionMs, /* resetToDefaultPosition= */ false);
  }

  @Override
  public void setPlaylistMetadata(MediaMetadata playlistMetadata) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_PLAYLIST_METADATA)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.setPlaylistMetadata(
            controllerStub, seq, playlistMetadata.toBundle(getSessionInterfaceVersion())));

    if (!playerInfo.playlistMetadata.equals(playlistMetadata)) {
      playerInfo = playerInfo.copyWithPlaylistMetadata(playlistMetadata);
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_PLAYLIST_METADATA_CHANGED,
          listener -> listener.onPlaylistMetadataChanged(playlistMetadata));
      listeners.flushEvents();
    }
  }

  @Override
  public MediaMetadata getPlaylistMetadata() {
    return playerInfo.playlistMetadata;
  }

  @Override
  public void addMediaItem(MediaItem mediaItem) {
    if (!isPlayerCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.addMediaItem(
            controllerStub,
            seq,
            mediaItem.toBundleIncludeLocalConfiguration(getSessionInterfaceVersion())));

    addMediaItemsInternal(
        getCurrentTimeline().getWindowCount(), Collections.singletonList(mediaItem));
  }

  @Override
  public void addMediaItem(int index, MediaItem mediaItem) {
    if (!isPlayerCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
      return;
    }
    checkArgument(index >= 0);

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.addMediaItemWithIndex(
            controllerStub,
            seq,
            index,
            mediaItem.toBundleIncludeLocalConfiguration(getSessionInterfaceVersion())));

    addMediaItemsInternal(index, Collections.singletonList(mediaItem));
  }

  @Override
  public void addMediaItems(List<MediaItem> mediaItems) {
    if (!isPlayerCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.addMediaItems(
            controllerStub,
            seq,
            new BundleListRetriever(
                BundleCollectionUtil.toBundleList(
                    mediaItems,
                    item ->
                        item.toBundleIncludeLocalConfiguration(getSessionInterfaceVersion())))));

    addMediaItemsInternal(getCurrentTimeline().getWindowCount(), mediaItems);
  }

  @Override
  public void addMediaItems(int index, List<MediaItem> mediaItems) {
    if (!isPlayerCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
      return;
    }
    checkArgument(index >= 0);

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.addMediaItemsWithIndex(
            controllerStub,
            seq,
            index,
            new BundleListRetriever(
                BundleCollectionUtil.toBundleList(
                    mediaItems,
                    item ->
                        item.toBundleIncludeLocalConfiguration(getSessionInterfaceVersion())))));

    addMediaItemsInternal(index, mediaItems);
  }

  private void addMediaItemsInternal(int index, List<MediaItem> mediaItems) {
    if (mediaItems.isEmpty()) {
      return;
    }
    if (playerInfo.timeline.isEmpty()) {
      // Handle initial items in a playlist as a set operation to ensure state changes and initial
      // position are updated correctly.
      setMediaItemsInternal(
          mediaItems,
          /* startIndex= */ C.INDEX_UNSET,
          /* startPositionMs= */ C.TIME_UNSET,
          /* resetToDefaultPosition= */ false);
      return;
    }
    // Add media items to the end of the timeline if the index exceeds the window count.
    index = min(index, playerInfo.timeline.getWindowCount());
    PlayerInfo newPlayerInfo =
        maskPlayerInfoForAddedItems(
            playerInfo, index, mediaItems, getCurrentPosition(), getContentPosition());
    @Player.MediaItemTransitionReason
    @Nullable Integer mediaItemTransitionReason =
        playerInfo.timeline.isEmpty() ? Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED : null;
    updatePlayerInfo(
        newPlayerInfo,
        /* timelineChangeReason= */ Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        /* playWhenReadyChangeReason= */ null,
        /* positionDiscontinuityReason= */ null,
        /* mediaItemTransitionReason= */ mediaItemTransitionReason);
  }

  /**
   * Returns a masking {@link PlayerInfo} for the added {@linkplain MediaItem media items} with the
   * provided information.
   *
   * @param playerInfo The {@link PlayerInfo} that the new masking {@link PlayerInfo} is based on.
   * @param index The index at which the {@linkplain MediaItem media items} are added.
   * @param mediaItems The {@linkplain MediaItem media items} added.
   * @param currentPositionMs The current position in milliseconds.
   * @param currentContentPositionMs The current content position in milliseconds.
   * @return A masking {@link PlayerInfo}.
   */
  private static PlayerInfo maskPlayerInfoForAddedItems(
      PlayerInfo playerInfo,
      int index,
      List<MediaItem> mediaItems,
      long currentPositionMs,
      long currentContentPositionMs) {
    Timeline oldTimeline = playerInfo.timeline;
    List<Window> newWindows = new ArrayList<>();
    List<Period> newPeriods = new ArrayList<>();
    for (int i = 0; i < oldTimeline.getWindowCount(); i++) {
      newWindows.add(oldTimeline.getWindow(i, new Window()));
    }
    for (int i = 0; i < mediaItems.size(); i++) {
      newWindows.add(i + index, createNewWindow(mediaItems.get(i)));
    }
    rebuildPeriods(oldTimeline, newWindows, newPeriods);
    Timeline newTimeline = createMaskingTimeline(newWindows, newPeriods);

    int newMediaItemIndex;
    int newPeriodIndex;
    if (playerInfo.timeline.isEmpty()) {
      newMediaItemIndex = 0;
      newPeriodIndex = 0;
    } else {
      newMediaItemIndex =
          (playerInfo.sessionPositionInfo.positionInfo.mediaItemIndex >= index)
              ? playerInfo.sessionPositionInfo.positionInfo.mediaItemIndex + mediaItems.size()
              : playerInfo.sessionPositionInfo.positionInfo.mediaItemIndex;
      newPeriodIndex =
          (playerInfo.sessionPositionInfo.positionInfo.periodIndex >= index)
              ? playerInfo.sessionPositionInfo.positionInfo.periodIndex + mediaItems.size()
              : playerInfo.sessionPositionInfo.positionInfo.periodIndex;
    }
    return maskTimelineAndPositionInfo(
        playerInfo,
        newTimeline,
        newMediaItemIndex,
        newPeriodIndex,
        currentPositionMs,
        currentContentPositionMs,
        Player.DISCONTINUITY_REASON_INTERNAL);
  }

  @Override
  public void removeMediaItem(int index) {
    if (!isPlayerCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
      return;
    }
    checkArgument(index >= 0);

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.removeMediaItem(controllerStub, seq, index));

    removeMediaItemsInternal(/* fromIndex= */ index, /* toIndex= */ index + 1);
  }

  @Override
  public void removeMediaItems(int fromIndex, int toIndex) {
    if (!isPlayerCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
      return;
    }
    checkArgument(fromIndex >= 0 && toIndex >= fromIndex);

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.removeMediaItems(controllerStub, seq, fromIndex, toIndex));

    removeMediaItemsInternal(fromIndex, toIndex);
  }

  @Override
  public void clearMediaItems() {
    if (!isPlayerCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.clearMediaItems(controllerStub, seq));

    removeMediaItemsInternal(/* fromIndex= */ 0, /* toIndex= */ Integer.MAX_VALUE);
  }

  private void removeMediaItemsInternal(int fromIndex, int toIndex) {
    int playlistSize = playerInfo.timeline.getWindowCount();
    toIndex = min(toIndex, playlistSize);
    if (fromIndex >= playlistSize || fromIndex == toIndex || playlistSize == 0) {
      return;
    }
    boolean wasCurrentItemRemoved =
        getCurrentMediaItemIndex() >= fromIndex && getCurrentMediaItemIndex() < toIndex;
    PlayerInfo newPlayerInfo =
        maskPlayerInfoForRemovedItems(
            playerInfo,
            fromIndex,
            toIndex,
            /* isReplacingItems= */ false,
            getCurrentPosition(),
            getContentPosition());
    boolean didMediaItemTransitionHappen =
        playerInfo.sessionPositionInfo.positionInfo.mediaItemIndex >= fromIndex
            && playerInfo.sessionPositionInfo.positionInfo.mediaItemIndex < toIndex;
    updatePlayerInfo(
        newPlayerInfo,
        /* timelineChangeReason= */ Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        /* playWhenReadyChangeReason= */ null,
        /* positionDiscontinuityReason= */ wasCurrentItemRemoved
            ? Player.DISCONTINUITY_REASON_REMOVE
            : null,
        /* mediaItemTransitionReason= */ didMediaItemTransitionHappen
            ? Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
            : null);
  }

  /**
   * Returns a masking {@link PlayerInfo} for the removed {@linkplain MediaItem media items} with
   * the provided information.
   *
   * @param playerInfo The {@link PlayerInfo} that the new masking {@link PlayerInfo} is based on.
   * @param fromIndex The index at which to start removing media items (inclusive).
   * @param toIndex The index of the first item to be kept (exclusive).
   * @param isReplacingItems A boolean indicating whether the media items are removed due to
   *     replacing.
   * @param currentPositionMs The current position in milliseconds. This value will be used in the
   *     new masking {@link PlayerInfo} if the removal of the media items doesn't affect the current
   *     playback position.
   * @param currentContentPositionMs The current content position in milliseconds. This value will
   *     be used in the new masking {@link PlayerInfo} if the removal of the media items doesn't
   *     affect the current playback position.
   * @return A masking {@link PlayerInfo}.
   */
  private static PlayerInfo maskPlayerInfoForRemovedItems(
      PlayerInfo playerInfo,
      int fromIndex,
      int toIndex,
      boolean isReplacingItems,
      long currentPositionMs,
      long currentContentPositionMs) {
    Timeline oldTimeline = playerInfo.timeline;
    List<Window> newWindows = new ArrayList<>();
    List<Period> newPeriods = new ArrayList<>();
    for (int i = 0; i < oldTimeline.getWindowCount(); i++) {
      if (i < fromIndex || i >= toIndex) {
        newWindows.add(oldTimeline.getWindow(i, new Window()));
      }
    }
    rebuildPeriods(oldTimeline, newWindows, newPeriods);
    Timeline newTimeline = createMaskingTimeline(newWindows, newPeriods);

    int oldMediaItemIndex = getCurrentMediaItemIndexInternal(playerInfo);
    int newMediaItemIndex = oldMediaItemIndex;
    int oldPeriodIndex = playerInfo.sessionPositionInfo.positionInfo.periodIndex;
    int newPeriodIndex = oldPeriodIndex;
    Window window = new Window();
    boolean currentItemRemoved = oldMediaItemIndex >= fromIndex && oldMediaItemIndex < toIndex;
    if (newTimeline.isEmpty()) {
      newMediaItemIndex = C.INDEX_UNSET;
      newPeriodIndex = 0;
    } else {
      if (currentItemRemoved) {
        int oldNextMediaItemIndex =
            resolveSubsequentMediaItemIndex(
                playerInfo.repeatMode,
                playerInfo.shuffleModeEnabled,
                oldMediaItemIndex,
                oldTimeline,
                fromIndex,
                toIndex);
        if (oldNextMediaItemIndex == C.INDEX_UNSET) {
          newMediaItemIndex = newTimeline.getFirstWindowIndex(playerInfo.shuffleModeEnabled);
        } else if (oldNextMediaItemIndex >= toIndex) {
          newMediaItemIndex = oldNextMediaItemIndex - (toIndex - fromIndex);
        } else {
          newMediaItemIndex = oldNextMediaItemIndex;
        }
        newPeriodIndex = newTimeline.getWindow(newMediaItemIndex, window).firstPeriodIndex;
      } else if (oldMediaItemIndex >= toIndex) {
        newMediaItemIndex -= (toIndex - fromIndex);
        newPeriodIndex =
            getNewPeriodIndexWithoutRemovedPeriods(oldTimeline, oldPeriodIndex, fromIndex, toIndex);
      }
    }

    PlayerInfo newPlayerInfo;
    if (currentItemRemoved) {
      PositionInfo newPositionInfo;
      if (newMediaItemIndex == C.INDEX_UNSET) {
        newPositionInfo = SessionPositionInfo.DEFAULT_POSITION_INFO;
        newPlayerInfo =
            maskTimelineAndPositionInfo(
                playerInfo,
                newTimeline,
                newPositionInfo,
                SessionPositionInfo.DEFAULT,
                Player.DISCONTINUITY_REASON_REMOVE);
      } else if (isReplacingItems) {
        newPlayerInfo =
            maskTimelineAndPositionInfo(
                playerInfo,
                newTimeline,
                newMediaItemIndex,
                newPeriodIndex,
                currentPositionMs,
                currentContentPositionMs,
                Player.DISCONTINUITY_REASON_REMOVE);
      } else {
        Window newWindow = newTimeline.getWindow(newMediaItemIndex, new Window());
        long defaultPositionMs = newWindow.getDefaultPositionMs();
        long durationMs = newWindow.getDurationMs();
        newPositionInfo =
            new PositionInfo(
                /* windowUid= */ null,
                newMediaItemIndex,
                newWindow.mediaItem,
                /* periodUid= */ null,
                newPeriodIndex,
                /* positionMs= */ defaultPositionMs,
                /* contentPositionMs= */ defaultPositionMs,
                /* adGroupIndex= */ C.INDEX_UNSET,
                /* adIndexInAdGroup= */ C.INDEX_UNSET);
        newPlayerInfo =
            maskTimelineAndPositionInfo(
                playerInfo,
                newTimeline,
                newPositionInfo,
                new SessionPositionInfo(
                    newPositionInfo,
                    /* isPlayingAd= */ false,
                    /* eventTimeMs= */ SystemClock.elapsedRealtime(),
                    /* durationMs= */ durationMs,
                    /* bufferedPositionMs= */ defaultPositionMs,
                    /* bufferedPercentage= */ calculateBufferedPercentage(
                        defaultPositionMs, durationMs),
                    /* totalBufferedDurationMs= */ 0,
                    /* currentLiveOffsetMs= */ C.TIME_UNSET,
                    /* contentDurationMs= */ durationMs,
                    /* contentBufferedPositionMs= */ defaultPositionMs),
                Player.DISCONTINUITY_REASON_REMOVE);
      }
    } else {
      newPlayerInfo =
          maskTimelineAndPositionInfo(
              playerInfo,
              newTimeline,
              newMediaItemIndex,
              newPeriodIndex,
              currentPositionMs,
              currentContentPositionMs,
              Player.DISCONTINUITY_REASON_REMOVE);
    }

    // Player transitions to Player.STATE_ENDED if the current index is part of the removed tail.
    final boolean transitionsToEnded =
        newPlayerInfo.playbackState != Player.STATE_IDLE
            && newPlayerInfo.playbackState != Player.STATE_ENDED
            && fromIndex < toIndex
            && toIndex == oldTimeline.getWindowCount()
            && oldMediaItemIndex >= fromIndex;
    if (transitionsToEnded) {
      newPlayerInfo =
          newPlayerInfo.copyWithPlaybackState(Player.STATE_ENDED, /* playerError= */ null);
    }

    return newPlayerInfo;
  }

  @Override
  public void moveMediaItem(int currentIndex, int newIndex) {
    if (!isPlayerCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
      return;
    }
    checkArgument(currentIndex >= 0 && newIndex >= 0);

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.moveMediaItem(controllerStub, seq, currentIndex, newIndex));

    moveMediaItemsInternal(
        /* fromIndex= */ currentIndex, /* toIndex= */ currentIndex + 1, newIndex);
  }

  @Override
  public void moveMediaItems(int fromIndex, int toIndex, int newIndex) {
    if (!isPlayerCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
      return;
    }
    checkArgument(fromIndex >= 0 && fromIndex <= toIndex && newIndex >= 0);

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.moveMediaItems(controllerStub, seq, fromIndex, toIndex, newIndex));

    moveMediaItemsInternal(fromIndex, toIndex, newIndex);
  }

  @Override
  public void replaceMediaItem(int index, MediaItem mediaItem) {
    if (!isPlayerCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
      return;
    }
    checkArgument(index >= 0);

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) -> {
      if (getSessionInterfaceVersion() >= 2) {
        iSession.replaceMediaItem(
            controllerStub,
            seq,
            index,
            mediaItem.toBundleIncludeLocalConfiguration(getSessionInterfaceVersion()));
      } else {
        iSession.addMediaItemWithIndex(
            controllerStub,
            seq,
            index + 1,
            mediaItem.toBundleIncludeLocalConfiguration(getSessionInterfaceVersion()));
        iSession.removeMediaItem(controllerStub, seq, index);
      }
    });
    replaceMediaItemsInternal(
        /* fromIndex= */ index, /* toIndex= */ index + 1, ImmutableList.of(mediaItem));
  }

  @Override
  public void replaceMediaItems(int fromIndex, int toIndex, List<MediaItem> mediaItems) {
    if (!isPlayerCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
      return;
    }
    checkArgument(fromIndex >= 0 && fromIndex <= toIndex);

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) -> {
      IBinder mediaItemsBundleBinder =
          new BundleListRetriever(
              BundleCollectionUtil.toBundleList(
                  mediaItems,
                  item -> item.toBundleIncludeLocalConfiguration(getSessionInterfaceVersion())));
      if (getSessionInterfaceVersion() >= 2) {
        iSession.replaceMediaItems(controllerStub, seq, fromIndex, toIndex, mediaItemsBundleBinder);
      } else {
        iSession.addMediaItemsWithIndex(controllerStub, seq, toIndex, mediaItemsBundleBinder);
        iSession.removeMediaItems(controllerStub, seq, fromIndex, toIndex);
      }
    });
    replaceMediaItemsInternal(fromIndex, toIndex, mediaItems);
  }

  private void replaceMediaItemsInternal(int fromIndex, int toIndex, List<MediaItem> mediaItems) {
    int playlistSize = playerInfo.timeline.getWindowCount();
    if (fromIndex > playlistSize) {
      return;
    }
    if (playerInfo.timeline.isEmpty()) {
      // Handle initial items in a playlist as a set operation to ensure state changes and initial
      // position are updated correctly.
      setMediaItemsInternal(
          mediaItems,
          /* startIndex= */ C.INDEX_UNSET,
          /* startPositionMs= */ C.TIME_UNSET,
          /* resetToDefaultPosition= */ false);
      return;
    }
    toIndex = min(toIndex, playlistSize);
    PlayerInfo newPlayerInfo =
        maskPlayerInfoForAddedItems(
            playerInfo, toIndex, mediaItems, getCurrentPosition(), getContentPosition());
    newPlayerInfo =
        maskPlayerInfoForRemovedItems(
            newPlayerInfo,
            fromIndex,
            toIndex,
            /* isReplacingItems= */ true,
            getCurrentPosition(),
            getContentPosition());
    boolean wasCurrentItemReplaced =
        playerInfo.sessionPositionInfo.positionInfo.mediaItemIndex >= fromIndex
            && playerInfo.sessionPositionInfo.positionInfo.mediaItemIndex < toIndex;
    updatePlayerInfo(
        newPlayerInfo,
        /* timelineChangeReason= */ Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        /* playWhenReadyChangeReason= */ null,
        /* positionDiscontinuityReason= */ wasCurrentItemReplaced
            ? Player.DISCONTINUITY_REASON_REMOVE
            : null,
        /* mediaItemTransitionReason= */ wasCurrentItemReplaced
            ? Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
            : null);
  }

  @Override
  public int getCurrentPeriodIndex() {
    return playerInfo.sessionPositionInfo.positionInfo.periodIndex;
  }

  @Override
  public int getCurrentMediaItemIndex() {
    return getCurrentMediaItemIndexInternal(playerInfo);
  }

  // TODO(b/184479406): Get the index directly from Player rather than Timeline.
  @Override
  public int getPreviousMediaItemIndex() {
    return playerInfo.timeline.isEmpty()
        ? C.INDEX_UNSET
        : playerInfo.timeline.getPreviousWindowIndex(
            getCurrentMediaItemIndex(),
            convertRepeatModeForNavigation(playerInfo.repeatMode),
            playerInfo.shuffleModeEnabled);
  }

  // TODO(b/184479406): Get the index directly from Player rather than Timeline.
  @Override
  public int getNextMediaItemIndex() {
    return playerInfo.timeline.isEmpty()
        ? C.INDEX_UNSET
        : playerInfo.timeline.getNextWindowIndex(
            getCurrentMediaItemIndex(),
            convertRepeatModeForNavigation(playerInfo.repeatMode),
            playerInfo.shuffleModeEnabled);
  }

  @Override
  public boolean hasPreviousMediaItem() {
    return getPreviousMediaItemIndex() != C.INDEX_UNSET;
  }

  @Override
  public boolean hasNextMediaItem() {
    return getNextMediaItemIndex() != C.INDEX_UNSET;
  }

  @Override
  public void seekToPreviousMediaItem() {
    if (!isPlayerCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.seekToPreviousMediaItem(controllerStub, seq));

    if (getPreviousMediaItemIndex() != C.INDEX_UNSET) {
      seekToInternal(getPreviousMediaItemIndex(), /* positionMs= */ C.TIME_UNSET);
    }
  }

  @Override
  public void seekToNextMediaItem() {
    if (!isPlayerCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.seekToNextMediaItem(controllerStub, seq));

    if (getNextMediaItemIndex() != C.INDEX_UNSET) {
      seekToInternal(getNextMediaItemIndex(), /* positionMs= */ C.TIME_UNSET);
    }
  }

  @Override
  public void seekToPrevious() {
    if (!isPlayerCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.seekToPrevious(controllerStub, seq));

    Timeline timeline = getCurrentTimeline();
    if (timeline.isEmpty() || isPlayingAd()) {
      return;
    }
    boolean hasPreviousMediaItem = hasPreviousMediaItem();
    Window window = timeline.getWindow(getCurrentMediaItemIndex(), new Window());
    if (window.isDynamic && window.isLive()) {
      if (hasPreviousMediaItem) {
        seekToInternal(getPreviousMediaItemIndex(), /* positionMs= */ C.TIME_UNSET);
      }
    } else if (hasPreviousMediaItem && getCurrentPosition() <= getMaxSeekToPreviousPosition()) {
      seekToInternal(getPreviousMediaItemIndex(), /* positionMs= */ C.TIME_UNSET);
    } else {
      seekToInternal(getCurrentMediaItemIndex(), /* positionMs= */ 0);
    }
  }

  @Override
  public long getMaxSeekToPreviousPosition() {
    return playerInfo.maxSeekToPreviousPositionMs;
  }

  @Override
  public void seekToNext() {
    if (!isPlayerCommandAvailable(Player.COMMAND_SEEK_TO_NEXT)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.seekToNext(controllerStub, seq));

    Timeline timeline = getCurrentTimeline();
    if (timeline.isEmpty() || isPlayingAd()) {
      return;
    }
    if (hasNextMediaItem()) {
      seekToInternal(getNextMediaItemIndex(), /* positionMs= */ C.TIME_UNSET);
    } else {
      Window window = timeline.getWindow(getCurrentMediaItemIndex(), new Window());
      if (window.isDynamic && window.isLive()) {
        seekToInternal(getCurrentMediaItemIndex(), /* positionMs= */ C.TIME_UNSET);
      }
    }
  }

  @Override
  public int getRepeatMode() {
    return playerInfo.repeatMode;
  }

  @Override
  public void setRepeatMode(@Player.RepeatMode int repeatMode) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_REPEAT_MODE)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.setRepeatMode(controllerStub, seq, repeatMode));

    if (playerInfo.repeatMode != repeatMode) {
      playerInfo = playerInfo.copyWithRepeatMode(repeatMode);

      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_REPEAT_MODE_CHANGED,
          listener -> listener.onRepeatModeChanged(repeatMode));
      listeners.flushEvents();
    }
  }

  @Override
  public boolean getShuffleModeEnabled() {
    return playerInfo.shuffleModeEnabled;
  }

  @Override
  public void setShuffleModeEnabled(boolean shuffleModeEnabled) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.setShuffleModeEnabled(controllerStub, seq, shuffleModeEnabled));

    if (playerInfo.shuffleModeEnabled != shuffleModeEnabled) {
      playerInfo = playerInfo.copyWithShuffleModeEnabled(shuffleModeEnabled);

      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
          listener -> listener.onShuffleModeEnabledChanged(shuffleModeEnabled));
      listeners.flushEvents();
    }
  }

  @Override
  public CueGroup getCurrentCues() {
    return playerInfo.cueGroup;
  }

  @Override
  public float getVolume() {
    return playerInfo.volume;
  }

  @Override
  public void setVolume(float volume) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_VOLUME)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.setVolume(controllerStub, seq, volume));

    if (playerInfo.volume != volume) {
      playerInfo = playerInfo.copyWithVolume(volume);
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_VOLUME_CHANGED,
          listener -> listener.onVolumeChanged(volume));
      listeners.flushEvents();
    }
  }

  @Override
  public void mute() {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_VOLUME)) {
      return;
    }

    float newVolume = 0f;
    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) -> {
      if (getSessionInterfaceVersion() >= 6) {
        iSession.mute(controllerStub, seq);
      } else {
        iSession.setVolume(controllerStub, seq, newVolume);
      }
    });

    if (playerInfo.volume != newVolume) {
      playerInfo = playerInfo.copyWithVolume(newVolume);
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_VOLUME_CHANGED,
          listener -> listener.onVolumeChanged(newVolume));
      listeners.flushEvents();
    }
  }

  @Override
  public void unmute() {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_VOLUME)) {
      return;
    }

    float unmuteVolume = playerInfo.unmuteVolume;
    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) -> {
      if (getSessionInterfaceVersion() >= 6) {
        iSession.unmute(controllerStub, seq);
      } else {
        iSession.setVolume(controllerStub, seq, unmuteVolume);
      }
    });

    if (playerInfo.volume != playerInfo.unmuteVolume && playerInfo.volume == 0) {
      playerInfo = playerInfo.copyWithVolume(unmuteVolume);
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_VOLUME_CHANGED,
          listener -> listener.onVolumeChanged(unmuteVolume));
      listeners.flushEvents();
    }
  }

  @Override
  public DeviceInfo getDeviceInfo() {
    return playerInfo.deviceInfo;
  }

  @Override
  public int getDeviceVolume() {
    return playerInfo.deviceVolume;
  }

  @Override
  public boolean isDeviceMuted() {
    return playerInfo.deviceMuted;
  }

  /**
   * @deprecated Use {@link #setDeviceVolume(int, int)} instead.
   */
  @SuppressWarnings("deprecation") // Checking deprecated command codes
  @Deprecated
  @Override
  public void setDeviceVolume(int volume) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_DEVICE_VOLUME)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.setDeviceVolume(controllerStub, seq, volume));

    DeviceInfo deviceInfo = getDeviceInfo();
    if (playerInfo.deviceVolume != volume
        && deviceInfo.minVolume <= volume
        && (deviceInfo.maxVolume == 0 || volume <= deviceInfo.maxVolume)) {
      playerInfo = playerInfo.copyWithDeviceVolume(volume, playerInfo.deviceMuted);

      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_DEVICE_VOLUME_CHANGED,
          listener -> listener.onDeviceVolumeChanged(volume, playerInfo.deviceMuted));
      listeners.flushEvents();
    }
  }

  @Override
  public void setDeviceVolume(int volume, @C.VolumeFlags int flags) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.setDeviceVolumeWithFlags(controllerStub, seq, volume, flags));

    DeviceInfo deviceInfo = getDeviceInfo();
    if (playerInfo.deviceVolume != volume
        && deviceInfo.minVolume <= volume
        && (deviceInfo.maxVolume == 0 || volume <= deviceInfo.maxVolume)) {
      playerInfo = playerInfo.copyWithDeviceVolume(volume, playerInfo.deviceMuted);

      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_DEVICE_VOLUME_CHANGED,
          listener -> listener.onDeviceVolumeChanged(volume, playerInfo.deviceMuted));
      listeners.flushEvents();
    }
  }

  /**
   * @deprecated Use {@link #increaseDeviceVolume(int)} instead.
   */
  @SuppressWarnings("deprecation") // Checking deprecated command codes
  @Deprecated
  @Override
  public void increaseDeviceVolume() {
    if (!isPlayerCommandAvailable(Player.COMMAND_ADJUST_DEVICE_VOLUME)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.increaseDeviceVolume(controllerStub, seq));

    int newDeviceVolume = playerInfo.deviceVolume + 1;
    int maxVolume = getDeviceInfo().maxVolume;
    if (maxVolume == 0 || newDeviceVolume <= maxVolume) {
      playerInfo = playerInfo.copyWithDeviceVolume(newDeviceVolume, playerInfo.deviceMuted);
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_DEVICE_VOLUME_CHANGED,
          listener -> listener.onDeviceVolumeChanged(newDeviceVolume, playerInfo.deviceMuted));
      listeners.flushEvents();
    }
  }

  @Override
  public void increaseDeviceVolume(@C.VolumeFlags int flags) {
    if (!isPlayerCommandAvailable(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.increaseDeviceVolumeWithFlags(controllerStub, seq, flags));

    int newDeviceVolume = playerInfo.deviceVolume + 1;
    int maxVolume = getDeviceInfo().maxVolume;
    if (maxVolume == 0 || newDeviceVolume <= maxVolume) {
      playerInfo = playerInfo.copyWithDeviceVolume(newDeviceVolume, playerInfo.deviceMuted);
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_DEVICE_VOLUME_CHANGED,
          listener -> listener.onDeviceVolumeChanged(newDeviceVolume, playerInfo.deviceMuted));
      listeners.flushEvents();
    }
  }

  /**
   * @deprecated Use {@link #decreaseDeviceVolume(int)} instead.
   */
  @SuppressWarnings("deprecation") // Checking deprecated command codes
  @Deprecated
  @Override
  public void decreaseDeviceVolume() {
    if (!isPlayerCommandAvailable(Player.COMMAND_ADJUST_DEVICE_VOLUME)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.decreaseDeviceVolume(controllerStub, seq));

    int newDeviceVolume = playerInfo.deviceVolume - 1;
    if (newDeviceVolume >= getDeviceInfo().minVolume) {
      playerInfo = playerInfo.copyWithDeviceVolume(newDeviceVolume, playerInfo.deviceMuted);
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_DEVICE_VOLUME_CHANGED,
          listener -> listener.onDeviceVolumeChanged(newDeviceVolume, playerInfo.deviceMuted));
      listeners.flushEvents();
    }
  }

  @Override
  public void decreaseDeviceVolume(@C.VolumeFlags int flags) {
    if (!isPlayerCommandAvailable(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.decreaseDeviceVolumeWithFlags(controllerStub, seq, flags));

    int newDeviceVolume = playerInfo.deviceVolume - 1;
    if (newDeviceVolume >= getDeviceInfo().minVolume) {
      playerInfo = playerInfo.copyWithDeviceVolume(newDeviceVolume, playerInfo.deviceMuted);
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_DEVICE_VOLUME_CHANGED,
          listener -> listener.onDeviceVolumeChanged(newDeviceVolume, playerInfo.deviceMuted));
      listeners.flushEvents();
    }
  }

  /**
   * @deprecated Use {@link #setDeviceMuted(boolean, int)} instead.
   */
  @SuppressWarnings("deprecation") // Checking deprecated command codes
  @Deprecated
  @Override
  public void setDeviceMuted(boolean muted) {
    if (!isPlayerCommandAvailable(Player.COMMAND_ADJUST_DEVICE_VOLUME)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.setDeviceMuted(controllerStub, seq, muted));

    if (playerInfo.deviceMuted != muted) {
      playerInfo = playerInfo.copyWithDeviceVolume(playerInfo.deviceVolume, muted);
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_DEVICE_VOLUME_CHANGED,
          listener -> listener.onDeviceVolumeChanged(playerInfo.deviceVolume, muted));
      listeners.flushEvents();
    }
  }

  @Override
  public void setDeviceMuted(boolean muted, @C.VolumeFlags int flags) {
    if (!isPlayerCommandAvailable(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand(
        (iSession, seq) -> iSession.setDeviceMutedWithFlags(controllerStub, seq, muted, flags));

    if (playerInfo.deviceMuted != muted) {
      playerInfo = playerInfo.copyWithDeviceVolume(playerInfo.deviceVolume, muted);
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_DEVICE_VOLUME_CHANGED,
          listener -> listener.onDeviceVolumeChanged(playerInfo.deviceVolume, muted));
      listeners.flushEvents();
    }
  }

  @Override
  public void setAudioAttributes(AudioAttributes audioAttributes, boolean handleAudioFocus) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_AUDIO_ATTRIBUTES)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.setAudioAttributes(
            controllerStub, seq, audioAttributes.toBundle(), handleAudioFocus));

    if (!playerInfo.audioAttributes.equals(audioAttributes)) {
      playerInfo = playerInfo.copyWithAudioAttributes(audioAttributes);
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_AUDIO_ATTRIBUTES_CHANGED,
          listener -> listener.onAudioAttributesChanged(audioAttributes));
      listeners.flushEvents();
    }
  }

  @Override
  public VideoSize getVideoSize() {
    return playerInfo.videoSize;
  }

  @Override
  public Size getSurfaceSize() {
    return surfaceSize;
  }

  @Override
  public void clearVideoSurface() {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE)) {
      return;
    }

    clearSurfacesAndCallbacks();
    setVideoSurfaceWithSize(/* surface= */ null, /* width= */ 0, /* height= */ 0);
    onSurfaceSizeChanged(/* width= */ 0, /* height= */ 0);
  }

  @Override
  public void clearVideoSurface(@Nullable Surface surface) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE)) {
      return;
    }

    if (surface == null || videoSurface != surface) {
      return;
    }
    clearVideoSurface();
  }

  @Override
  public void setVideoSurface(@Nullable Surface surface) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE)) {
      return;
    }

    clearSurfacesAndCallbacks();
    videoSurface = surface;
    int newSurfaceSize = surface == null ? 0 : C.LENGTH_UNSET;
    setVideoSurfaceWithSize(surface, newSurfaceSize, newSurfaceSize);
    onSurfaceSizeChanged(/* width= */ newSurfaceSize, /* height= */ newSurfaceSize);
  }

  @Override
  public void setVideoSurfaceHolder(@Nullable SurfaceHolder surfaceHolder) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE)) {
      return;
    }

    if (surfaceHolder == null) {
      clearVideoSurface();
      return;
    }

    if (videoSurfaceHolder == surfaceHolder) {
      return;
    }
    clearSurfacesAndCallbacks();
    videoSurfaceHolder = surfaceHolder;
    videoSurfaceHolder.addCallback(surfaceCallback);

    @Nullable Surface surface = surfaceHolder.getSurface();
    if (surface != null && surface.isValid()) {
      videoSurface = surface;
      Rect surfaceSize = surfaceHolder.getSurfaceFrame();
      setVideoSurfaceWithSize(surface, surfaceSize.width(), surfaceSize.height());
      onSurfaceSizeChanged(surfaceSize.width(), surfaceSize.height());
    } else {
      videoSurface = null;
      setVideoSurfaceWithSize(/* surface= */ null, /* width= */ 0, /* height= */ 0);
      onSurfaceSizeChanged(/* width= */ 0, /* height= */ 0);
    }
  }

  @Override
  public void clearVideoSurfaceHolder(@Nullable SurfaceHolder surfaceHolder) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE)) {
      return;
    }

    if (surfaceHolder == null || videoSurfaceHolder != surfaceHolder) {
      return;
    }
    clearVideoSurface();
  }

  @Override
  public void setVideoSurfaceView(@Nullable SurfaceView surfaceView) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE)) {
      return;
    }

    @Nullable SurfaceHolder surfaceHolder = surfaceView == null ? null : surfaceView.getHolder();
    setVideoSurfaceHolder(surfaceHolder);
  }

  @Override
  public void clearVideoSurfaceView(@Nullable SurfaceView surfaceView) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE)) {
      return;
    }

    @Nullable SurfaceHolder surfaceHolder = surfaceView == null ? null : surfaceView.getHolder();
    clearVideoSurfaceHolder(surfaceHolder);
  }

  @Override
  public void setVideoTextureView(@Nullable TextureView textureView) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE)) {
      return;
    }

    if (textureView == null) {
      clearVideoSurface();
      return;
    }

    if (videoTextureView == textureView) {
      return;
    }

    clearSurfacesAndCallbacks();
    videoTextureView = textureView;
    videoTextureView.setSurfaceTextureListener(surfaceCallback);

    @Nullable SurfaceTexture surfaceTexture = textureView.getSurfaceTexture();
    if (surfaceTexture == null) {
      setVideoSurfaceWithSize(/* surface= */ null, /* width= */ 0, /* height= */ 0);
      onSurfaceSizeChanged(/* width= */ 0, /* height= */ 0);
    } else {
      videoSurface = new Surface(surfaceTexture);
      setVideoSurfaceWithSize(videoSurface, textureView.getWidth(), textureView.getHeight());
      onSurfaceSizeChanged(textureView.getWidth(), textureView.getHeight());
    }
  }

  @Override
  public void clearVideoTextureView(@Nullable TextureView textureView) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_VIDEO_SURFACE)) {
      return;
    }

    if (textureView == null || videoTextureView != textureView) {
      return;
    }
    clearVideoSurface();
  }

  private void setVideoSurfaceWithSize(@Nullable Surface surface, int width, int height) {
    if (!isConnected()) {
      return;
    }
    if (getSessionInterfaceVersion() >= 8) {
      dispatchRemoteSessionTaskWithPlayerCommandAndWaitForFuture((iSession, seq) ->
          iSession.setVideoSurfaceWithSize(controllerStub, seq, surface, width, height));
    } else {
      dispatchRemoteSessionTaskWithPlayerCommandAndWaitForFuture(
          (iSession, seq) -> iSession.setVideoSurface(controllerStub, seq, surface));
    }
  }

  @Override
  public MediaMetadata getMediaMetadata() {
    return playerInfo.mediaMetadata;
  }

  @Override
  public Commands getAvailableCommands() {
    return intersectedPlayerCommands;
  }

  @Override
  public Tracks getCurrentTracks() {
    return playerInfo.currentTracks;
  }

  @Override
  public TrackSelectionParameters getTrackSelectionParameters() {
    return playerInfo.trackSelectionParameters;
  }

  @Override
  public void setTrackSelectionParameters(TrackSelectionParameters parameters) {
    if (!isPlayerCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)) {
      return;
    }

    dispatchRemoteSessionTaskWithPlayerCommand((iSession, seq) ->
        iSession.setTrackSelectionParameters(controllerStub, seq, parameters.toBundle()));

    if (parameters != playerInfo.trackSelectionParameters) {
      playerInfo = playerInfo.copyWithTrackSelectionParameters(parameters);

      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_TRACK_SELECTION_PARAMETERS_CHANGED,
          listener -> listener.onTrackSelectionParametersChanged(parameters));
      listeners.flushEvents();
    }
  }

  @Override
  public SessionCommands getAvailableSessionCommands() {
    return sessionCommands;
  }

  @Override
  public Context getContext() {
    return context;
  }

  @Override
  public @Nullable MediaBrowserCompat getBrowserCompat() {
    return null;
  }

  @Override
  public IMediaController getBinder() {
    return controllerStub;
  }

  private static Timeline createMaskingTimeline(List<Window> windows, List<Period> periods) {
    return new RemotableTimeline(
        new ImmutableList.Builder<Window>().addAll(windows).build(),
        new ImmutableList.Builder<Period>().addAll(periods).build(),
        MediaUtils.generateUnshuffledIndices(windows.size()));
  }

  private void setMediaItemsInternal(
      List<MediaItem> mediaItems,
      int startIndex,
      long startPositionMs,
      boolean resetToDefaultPosition) {
    List<Window> windows = new ArrayList<>();
    List<Period> periods = new ArrayList<>();
    for (int i = 0; i < mediaItems.size(); i++) {
      windows.add(LegacyConversions.convertToWindow(mediaItems.get(i), i));
      periods.add(LegacyConversions.convertToPeriod(i));
    }

    Timeline newTimeline = createMaskingTimeline(windows, periods);
    if (!newTimeline.isEmpty() && startIndex >= newTimeline.getWindowCount()) {
      throw new IllegalSeekPositionException(newTimeline, startIndex, startPositionMs);
    }

    boolean correctedStartIndex = false;
    if (resetToDefaultPosition) {
      startIndex =
          newTimeline.isEmpty()
              ? 0
              : newTimeline.getFirstWindowIndex(playerInfo.shuffleModeEnabled);
      startPositionMs = C.TIME_UNSET;
    } else if (startIndex == C.INDEX_UNSET) {
      startIndex = playerInfo.sessionPositionInfo.positionInfo.mediaItemIndex;
      startPositionMs = playerInfo.sessionPositionInfo.positionInfo.positionMs;
      if (!newTimeline.isEmpty() && startIndex >= newTimeline.getWindowCount()) {
        correctedStartIndex = true;
        startIndex = newTimeline.getFirstWindowIndex(playerInfo.shuffleModeEnabled);
        startPositionMs = C.TIME_UNSET;
      }
    }
    PositionInfo newPositionInfo;
    SessionPositionInfo newSessionPositionInfo;
    @Nullable PeriodInfo periodInfo = getPeriodInfo(newTimeline, startIndex, startPositionMs);
    if (periodInfo == null) {
      // Timeline is empty.
      newPositionInfo =
          new PositionInfo(
              /* windowUid= */ null,
              startIndex,
              /* mediaItem= */ null,
              /* periodUid= */ null,
              startIndex,
              /* positionMs= */ startPositionMs == C.TIME_UNSET ? 0 : startPositionMs,
              /* contentPositionMs= */ startPositionMs == C.TIME_UNSET ? 0 : startPositionMs,
              /* adGroupIndex= */ C.INDEX_UNSET,
              /* adIndexInAdGroup= */ C.INDEX_UNSET);
      newSessionPositionInfo =
          new SessionPositionInfo(
              newPositionInfo,
              /* isPlayingAd= */ false,
              /* eventTimeMs= */ SystemClock.elapsedRealtime(),
              /* durationMs= */ C.TIME_UNSET,
              /* bufferedPositionMs= */ startPositionMs == C.TIME_UNSET ? 0 : startPositionMs,
              /* bufferedPercentage= */ 0,
              /* totalBufferedDurationMs= */ 0,
              /* currentLiveOffsetMs= */ C.TIME_UNSET,
              /* contentDurationMs= */ C.TIME_UNSET,
              /* contentBufferedPositionMs= */ startPositionMs == C.TIME_UNSET
                  ? 0
                  : startPositionMs);
    } else {
      newPositionInfo =
          new PositionInfo(
              /* windowUid= */ null,
              startIndex,
              mediaItems.get(startIndex),
              /* periodUid= */ null,
              periodInfo.index,
              /* positionMs= */ usToMs(periodInfo.periodPositionUs),
              /* contentPositionMs= */ usToMs(periodInfo.periodPositionUs),
              /* adGroupIndex= */ C.INDEX_UNSET,
              /* adIndexInAdGroup= */ C.INDEX_UNSET);
      newSessionPositionInfo =
          new SessionPositionInfo(
              newPositionInfo,
              /* isPlayingAd= */ false,
              /* eventTimeMs= */ SystemClock.elapsedRealtime(),
              /* durationMs= */ C.TIME_UNSET,
              /* bufferedPositionMs= */ usToMs(periodInfo.periodPositionUs),
              /* bufferedPercentage= */ 0,
              /* totalBufferedDurationMs= */ 0,
              /* currentLiveOffsetMs= */ C.TIME_UNSET,
              /* contentDurationMs= */ C.TIME_UNSET,
              /* contentBufferedPositionMs= */ usToMs(periodInfo.periodPositionUs));
    }
    PlayerInfo newPlayerInfo =
        maskTimelineAndPositionInfo(
            playerInfo,
            newTimeline,
            newPositionInfo,
            newSessionPositionInfo,
            Player.DISCONTINUITY_REASON_REMOVE);

    // Mask the playback state.
    int maskingPlaybackState = newPlayerInfo.playbackState;
    if (startIndex != C.INDEX_UNSET && newPlayerInfo.playbackState != Player.STATE_IDLE) {
      if (newTimeline.isEmpty() || correctedStartIndex) {
        // Setting an empty timeline or invalid seek transitions to ended.
        maskingPlaybackState = Player.STATE_ENDED;
      } else {
        maskingPlaybackState = Player.STATE_BUFFERING;
      }
    }
    newPlayerInfo =
        newPlayerInfo.copyWithPlaybackState(maskingPlaybackState, playerInfo.playerError);

    updatePlayerInfo(
        newPlayerInfo,
        /* timelineChangeReason= */ Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
        /* playWhenReadyChangeReason= */ null,
        /* positionDiscontinuityReason= */ !playerInfo.timeline.isEmpty()
            ? Player.DISCONTINUITY_REASON_REMOVE
            : null,
        /* mediaItemTransitionReason= */ !playerInfo.timeline.isEmpty()
                || !newPlayerInfo.timeline.isEmpty()
            ? Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
            : null);
  }

  private void moveMediaItemsInternal(int fromIndex, int toIndex, int newIndex) {
    Timeline oldTimeline = playerInfo.timeline;
    int playlistSize = playerInfo.timeline.getWindowCount();
    toIndex = min(toIndex, playlistSize);
    newIndex = min(newIndex, playlistSize - (toIndex - fromIndex));
    if (fromIndex >= playlistSize || fromIndex == toIndex || fromIndex == newIndex) {
      return;
    }

    List<Window> newWindows = new ArrayList<>();
    List<Period> newPeriods = new ArrayList<>();

    for (int i = 0; i < playlistSize; i++) {
      newWindows.add(oldTimeline.getWindow(i, new Window()));
    }
    Util.moveItems(newWindows, fromIndex, toIndex, newIndex);
    rebuildPeriods(oldTimeline, newWindows, newPeriods);
    Timeline newTimeline = createMaskingTimeline(newWindows, newPeriods);

    if (!newTimeline.isEmpty()) {
      int oldWindowIndex = getCurrentMediaItemIndex();
      int newWindowIndex = oldWindowIndex;
      if (oldWindowIndex >= fromIndex && oldWindowIndex < toIndex) {
        // if old window index was part of items that should be moved.
        newWindowIndex = (oldWindowIndex - fromIndex) + newIndex;
      } else {
        if (toIndex <= oldWindowIndex && newIndex > oldWindowIndex) {
          // if items were moved from before the old window index to after the old window index.
          newWindowIndex = oldWindowIndex - (toIndex - fromIndex);
        } else if (toIndex > oldWindowIndex && newIndex <= oldWindowIndex) {
          // if items were moved from after the old window index to before the old window index.
          newWindowIndex = oldWindowIndex + (toIndex - fromIndex);
        }
      }
      Window window = new Window();
      int oldPeriodIndex = playerInfo.sessionPositionInfo.positionInfo.periodIndex;
      int deltaFromFirstPeriodIndex =
          oldPeriodIndex - oldTimeline.getWindow(oldWindowIndex, window).firstPeriodIndex;
      int newPeriodIndex =
          newTimeline.getWindow(newWindowIndex, window).firstPeriodIndex
              + deltaFromFirstPeriodIndex;
      PlayerInfo newPlayerInfo =
          maskTimelineAndPositionInfo(
              playerInfo,
              newTimeline,
              newWindowIndex,
              newPeriodIndex,
              getCurrentPosition(),
              getContentPosition(),
              Player.DISCONTINUITY_REASON_INTERNAL);

      updatePlayerInfo(
          newPlayerInfo,
          /* timelineChangeReason= */ Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED,
          /* playWhenReadyChangeReason= */ null,
          /* positionDiscontinuityReason= */ null,
          /* mediaItemTransitionReason= */ null);
    }
  }

  private void seekToInternalByOffset(long offsetMs) {
    long positionMs = getCurrentPosition() + offsetMs;
    long durationMs = getDuration();
    if (durationMs != C.TIME_UNSET) {
      positionMs = min(positionMs, durationMs);
    }
    positionMs = max(positionMs, 0);
    seekToInternal(getCurrentMediaItemIndex(), positionMs);
  }

  private void seekToInternal(int windowIndex, long positionMs) {
    Timeline timeline = playerInfo.timeline;
    if ((!timeline.isEmpty() && windowIndex >= timeline.getWindowCount()) || isPlayingAd()) {
      return;
    }

    @Player.State
    int newPlaybackState =
        getPlaybackState() == Player.STATE_IDLE ? Player.STATE_IDLE : Player.STATE_BUFFERING;
    PlayerInfo newPlayerInfo =
        playerInfo.copyWithPlaybackState(newPlaybackState, playerInfo.playerError);
    @Nullable PeriodInfo periodInfo = getPeriodInfo(timeline, windowIndex, positionMs);
    if (periodInfo == null) {
      // Timeline is empty.
      PositionInfo newPositionInfo =
          new PositionInfo(
              /* windowUid= */ null,
              windowIndex,
              /* mediaItem= */ null,
              /* periodUid= */ null,
              windowIndex,
              /* positionMs= */ positionMs == C.TIME_UNSET ? 0 : positionMs,
              /* contentPositionMs= */ positionMs == C.TIME_UNSET ? 0 : positionMs,
              /* adGroupIndex= */ C.INDEX_UNSET,
              /* adIndexInAdGroup= */ C.INDEX_UNSET);
      newPlayerInfo =
          maskTimelineAndPositionInfo(
              playerInfo,
              playerInfo.timeline,
              newPositionInfo,
              new SessionPositionInfo(
                  newPositionInfo,
                  playerInfo.sessionPositionInfo.isPlayingAd,
                  /* eventTimeMs= */ SystemClock.elapsedRealtime(),
                  playerInfo.sessionPositionInfo.durationMs,
                  /* bufferedPositionMs= */ positionMs == C.TIME_UNSET ? 0 : positionMs,
                  /* bufferedPercentage= */ 0,
                  /* totalBufferedDurationMs= */ 0,
                  playerInfo.sessionPositionInfo.currentLiveOffsetMs,
                  playerInfo.sessionPositionInfo.contentDurationMs,
                  /* contentBufferedPositionMs= */ positionMs == C.TIME_UNSET ? 0 : positionMs),
              DISCONTINUITY_REASON_SEEK);
    } else {
      newPlayerInfo = maskPositionInfo(newPlayerInfo, timeline, periodInfo);
    }
    boolean mediaItemTransition =
        !playerInfo.timeline.isEmpty()
            && newPlayerInfo.sessionPositionInfo.positionInfo.mediaItemIndex
                != playerInfo.sessionPositionInfo.positionInfo.mediaItemIndex;
    boolean positionDiscontinuity =
        mediaItemTransition
            || newPlayerInfo.sessionPositionInfo.positionInfo.positionMs
                != playerInfo.sessionPositionInfo.positionInfo.positionMs;
    if (!positionDiscontinuity) {
      return;
    }
    updatePlayerInfo(
        newPlayerInfo,
        /* timelineChangeReason= */ null,
        /* playWhenReadyChangeReason= */ null,
        /* positionDiscontinuityReason= */ DISCONTINUITY_REASON_SEEK,
        /* mediaItemTransitionReason= */ mediaItemTransition
            ? MEDIA_ITEM_TRANSITION_REASON_SEEK
            : null);
  }

  private void setPlayWhenReady(
      boolean playWhenReady, @Player.PlayWhenReadyChangeReason int playWhenReadyChangeReason) {
    // Transient audio focus loss will  be resolved by requesting focus again, so eagerly remove it
    // here in the masked value.
    @Player.PlaybackSuppressionReason int maskedSuppressionReason = getPlaybackSuppressionReason();
    if (maskedSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) {
      maskedSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE;
    }
    if (playerInfo.playWhenReady == playWhenReady
        && playerInfo.playbackSuppressionReason == maskedSuppressionReason) {
      return;
    }

    // Update position and then stop estimating until a new positionInfo arrives from the player.
    currentPositionMs =
        MediaUtils.getUpdatedCurrentPositionMs(
            this.playerInfo,
            currentPositionMs,
            lastSetPlayWhenReadyCalledTimeMs,
            getInstance().getTimeDiffMs());
    lastSetPlayWhenReadyCalledTimeMs = SystemClock.elapsedRealtime();
    PlayerInfo newPlayerInfo =
        this.playerInfo.copyWithPlayWhenReady(
            playWhenReady, playWhenReadyChangeReason, maskedSuppressionReason);
    updatePlayerInfo(
        newPlayerInfo,
        /* timelineChangeReason= */ null,
        playWhenReadyChangeReason,
        /* positionDiscontinuityReason= */ null,
        /* mediaItemTransitionReason= */ null);
  }

  private void updatePlayerInfo(
      PlayerInfo newPlayerInfo,
      @Player.TimelineChangeReason @Nullable Integer timelineChangeReason,
      @Player.PlayWhenReadyChangeReason @Nullable Integer playWhenReadyChangeReason,
      @Player.DiscontinuityReason @Nullable Integer positionDiscontinuityReason,
      @Player.MediaItemTransitionReason @Nullable Integer mediaItemTransitionReason) {
    // Assign player info immediately such that all getters return the right values, but keep
    // snapshot of previous and new states so that listener invocations are triggered correctly.
    PlayerInfo oldPlayerInfo = this.playerInfo;
    this.playerInfo = newPlayerInfo;
    if (!pendingMaskingSequencedFutureNumbers.isEmpty()
        && hasPeriodChanged(
            oldPlayerInfo, newPlayerInfo, positionDiscontinuityReason, mediaItemTransitionReason)) {
      // Defer period-transition track callbacks until the session confirms the new period's tracks.
      hasPendingPeriodTransitionForTracks = true;
    }

    notifyPlayerInfoListenersWithReasons(
        oldPlayerInfo,
        newPlayerInfo,
        timelineChangeReason,
        playWhenReadyChangeReason,
        positionDiscontinuityReason,
        mediaItemTransitionReason,
        /* hasPeriodChangedForTracks= */ false);
  }

  @SuppressWarnings("deprecation") // Implementing and calling deprecated listener methods.
  private void notifyPlayerInfoListenersWithReasons(
      PlayerInfo oldPlayerInfo,
      PlayerInfo newPlayerInfo,
      @Player.TimelineChangeReason @Nullable Integer timelineChangeReason,
      @Player.PlayWhenReadyChangeReason @Nullable Integer playWhenReadyChangeReason,
      @Player.DiscontinuityReason @Nullable Integer positionDiscontinuityReason,
      @Player.MediaItemTransitionReason @Nullable Integer mediaItemTransitionReason,
      boolean hasPeriodChangedForTracks) {

    if (timelineChangeReason != null) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_TIMELINE_CHANGED,
          listener -> listener.onTimelineChanged(newPlayerInfo.timeline, timelineChangeReason));
    }
    if (positionDiscontinuityReason != null) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_POSITION_DISCONTINUITY,
          listener ->
              listener.onPositionDiscontinuity(
                  newPlayerInfo.oldPositionInfo,
                  newPlayerInfo.newPositionInfo,
                  positionDiscontinuityReason));
    }
    MediaItem currentMediaItem = newPlayerInfo.getCurrentMediaItem();
    if (mediaItemTransitionReason != null) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_MEDIA_ITEM_TRANSITION,
          listener -> listener.onMediaItemTransition(currentMediaItem, mediaItemTransitionReason));
    }
    PlaybackException oldPlayerError = oldPlayerInfo.playerError;
    PlaybackException newPlayerError = newPlayerInfo.playerError;
    boolean errorsMatch =
        oldPlayerError == newPlayerError
            || (oldPlayerError != null && oldPlayerError.errorInfoEquals(newPlayerError));
    if (!errorsMatch) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_PLAYER_ERROR,
          listener -> listener.onPlayerErrorChanged(newPlayerError));
      if (newPlayerError != null) {
        listeners.queueEvent(
            /* eventFlag= */ Player.EVENT_PLAYER_ERROR,
            listener -> listener.onPlayerError(newPlayerError));
      }
    }
    if (!oldPlayerInfo.currentTracks.equals(newPlayerInfo.currentTracks)
        || (!newPlayerInfo.currentTracks.isEmpty() && hasPeriodChangedForTracks)) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_TRACKS_CHANGED,
          listener -> listener.onTracksChanged(newPlayerInfo.currentTracks));
    }
    if (!oldPlayerInfo.mediaMetadata.equals(newPlayerInfo.mediaMetadata)) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_MEDIA_METADATA_CHANGED,
          listener -> listener.onMediaMetadataChanged(newPlayerInfo.mediaMetadata));
    }
    if (oldPlayerInfo.isLoading != newPlayerInfo.isLoading) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_IS_LOADING_CHANGED,
          listener -> listener.onIsLoadingChanged(newPlayerInfo.isLoading));
    }
    if (oldPlayerInfo.playbackState != newPlayerInfo.playbackState) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_PLAYBACK_STATE_CHANGED,
          listener -> listener.onPlaybackStateChanged(newPlayerInfo.playbackState));
    }
    if (playWhenReadyChangeReason != null) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_PLAY_WHEN_READY_CHANGED,
          listener ->
              listener.onPlayWhenReadyChanged(
                  newPlayerInfo.playWhenReady, playWhenReadyChangeReason));
    }
    if (oldPlayerInfo.playbackSuppressionReason != newPlayerInfo.playbackSuppressionReason) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED,
          listener ->
              listener.onPlaybackSuppressionReasonChanged(newPlayerInfo.playbackSuppressionReason));
    }
    if (oldPlayerInfo.isPlaying != newPlayerInfo.isPlaying) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_IS_PLAYING_CHANGED,
          listener -> listener.onIsPlayingChanged(newPlayerInfo.isPlaying));
    }
    if (!oldPlayerInfo.playbackParameters.equals(newPlayerInfo.playbackParameters)) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
          listener -> listener.onPlaybackParametersChanged(newPlayerInfo.playbackParameters));
    }

    if (oldPlayerInfo.repeatMode != newPlayerInfo.repeatMode) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_REPEAT_MODE_CHANGED,
          listener -> listener.onRepeatModeChanged(newPlayerInfo.repeatMode));
    }
    if (oldPlayerInfo.shuffleModeEnabled != newPlayerInfo.shuffleModeEnabled) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
          listener -> listener.onShuffleModeEnabledChanged(newPlayerInfo.shuffleModeEnabled));
    }
    if (!oldPlayerInfo.playlistMetadata.equals(newPlayerInfo.playlistMetadata)) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_PLAYLIST_METADATA_CHANGED,
          listener -> listener.onPlaylistMetadataChanged(newPlayerInfo.playlistMetadata));
    }
    if (oldPlayerInfo.volume != newPlayerInfo.volume) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_VOLUME_CHANGED,
          listener -> listener.onVolumeChanged(newPlayerInfo.volume));
    }
    if (!oldPlayerInfo.audioAttributes.equals(newPlayerInfo.audioAttributes)) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_AUDIO_ATTRIBUTES_CHANGED,
          listener -> listener.onAudioAttributesChanged(newPlayerInfo.audioAttributes));
    }
    if (oldPlayerInfo.audioSessionId != newPlayerInfo.audioSessionId) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_AUDIO_SESSION_ID,
          listener -> listener.onAudioSessionIdChanged(newPlayerInfo.audioSessionId));
    }
    if (!oldPlayerInfo.cueGroup.cues.equals(newPlayerInfo.cueGroup.cues)) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_CUES,
          listener -> listener.onCues(newPlayerInfo.cueGroup.cues));
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_CUES, listener -> listener.onCues(newPlayerInfo.cueGroup));
    }
    if (!oldPlayerInfo.deviceInfo.equals(newPlayerInfo.deviceInfo)) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_DEVICE_INFO_CHANGED,
          listener -> listener.onDeviceInfoChanged(newPlayerInfo.deviceInfo));
    }
    if (oldPlayerInfo.deviceVolume != newPlayerInfo.deviceVolume
        || oldPlayerInfo.deviceMuted != newPlayerInfo.deviceMuted) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_DEVICE_VOLUME_CHANGED,
          listener ->
              listener.onDeviceVolumeChanged(
                  newPlayerInfo.deviceVolume, newPlayerInfo.deviceMuted));
    }
    if (!oldPlayerInfo.videoSize.equals(newPlayerInfo.videoSize)) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_VIDEO_SIZE_CHANGED,
          listener -> listener.onVideoSizeChanged(newPlayerInfo.videoSize));
    }
    if (oldPlayerInfo.seekBackIncrementMs != newPlayerInfo.seekBackIncrementMs) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_SEEK_BACK_INCREMENT_CHANGED,
          listener -> listener.onSeekBackIncrementChanged(newPlayerInfo.seekBackIncrementMs));
    }
    if (oldPlayerInfo.seekForwardIncrementMs != newPlayerInfo.seekForwardIncrementMs) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_SEEK_FORWARD_INCREMENT_CHANGED,
          listener -> listener.onSeekForwardIncrementChanged(newPlayerInfo.seekForwardIncrementMs));
    }
    if (oldPlayerInfo.maxSeekToPreviousPositionMs != newPlayerInfo.maxSeekToPreviousPositionMs) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_MAX_SEEK_TO_PREVIOUS_POSITION_CHANGED,
          listener ->
              listener.onMaxSeekToPreviousPositionChanged(
                  newPlayerInfo.maxSeekToPreviousPositionMs));
    }
    if (!oldPlayerInfo.trackSelectionParameters.equals(newPlayerInfo.trackSelectionParameters)) {
      listeners.queueEvent(
          /* eventFlag= */ Player.EVENT_TRACK_SELECTION_PARAMETERS_CHANGED,
          listener ->
              listener.onTrackSelectionParametersChanged(newPlayerInfo.trackSelectionParameters));
    }
    listeners.flushEvents();
  }

  private void requestConnectToService(Consumer<Boolean> onConnectionRequested) {
    int flags =
        SDK_INT >= 29
            ? Context.BIND_AUTO_CREATE | Context.BIND_INCLUDE_CAPABILITIES
            : Context.BIND_AUTO_CREATE;

    // Service. Needs to get fresh binder whenever connection is needed.
    Intent intent = new Intent(MediaSessionService.SERVICE_INTERFACE);
    intent.setClassName(token.getPackageName(), token.getServiceName());

    // Use bindService() instead of startForegroundService() to start session service for three
    // reasons.
    // 1. Prevent session service owner's stopSelf() from destroying service.
    //    With the startForegroundService(), service's call of stopSelf() will trigger immediate
    //    onDestroy() calls on the main thread even when onConnect() is running in another
    //    thread.
    // 2. Minimize APIs for developers to take care about.
    //    With bindService(), developers only need to take care about Service.onBind()
    //    but Service.onStartCommand() should be also taken care about with the
    //    startForegroundService().
    // 3. Future support for UI-less playback
    //    If a service wants to keep running, it should be either foreground service or
    //    bound service. But there had been request for the feature for system apps
    //    and using bindService() will be better fit with it.
    BackgroundExecutor.get()
        .execute(
            () -> {
              try {
                if (context.bindService(intent, serviceConnection, flags)) {
                  onConnectionRequested.accept(true);
                  return;
                }
                Log.w(TAG, "bind to " + token + " failed");
              } catch (SecurityException e) {
                Log.w(TAG, "bind to " + token + " not allowed", e);
              }
              onConnectionRequested.accept(false);
            });
  }

  private void requestConnectToSession(
      Bundle connectionHints, Consumer<Boolean> onConnectionRequested) {
    // If the session is not remote, it will answer swiftly. In order to support creating a media
    // controller in the media session service onCreate, connect in-place if not remote.
    (token.getBinder() instanceof MediaSessionStub
            ? MoreExecutors.directExecutor()
            : BackgroundExecutor.get())
        .execute(
            () -> {
              IMediaSession iSession =
                  IMediaSession.Stub.asInterface((IBinder) checkNotNull(token.getBinder()));
              int seq = sequencedFutureManager.obtainNextSequenceNumber();
              ConnectionRequest request =
                  new ConnectionRequest(
                      context.getPackageName(),
                      Process.myPid(),
                      connectionHints,
                      instance.getMaxCommandsForMediaItems());
              try {
                iSession.connect(controllerStub, seq, request.toBundle());
              } catch (RemoteException e) {
                Log.w(TAG, "Failed to call connection request.", e);
                onConnectionRequested.accept(false);
                return;
              }
              onConnectionRequested.accept(true);
            });
  }

  private void clearSurfacesAndCallbacks() {
    if (videoTextureView != null) {
      videoTextureView.setSurfaceTextureListener(null);
      videoTextureView = null;
    }
    if (videoSurfaceHolder != null) {
      videoSurfaceHolder.removeCallback(surfaceCallback);
      videoSurfaceHolder = null;
    }
    if (videoSurface != null) {
      videoSurface = null;
    }
  }

  /** Returns session interface if the controller can send the predefined command. */
  @Nullable IMediaSession getSessionInterfaceWithSessionCommandIfAble(
      @SessionCommand.CommandCode int commandCode) {
    checkArgument(commandCode != SessionCommand.COMMAND_CODE_CUSTOM);
    if (!sessionCommands.contains(commandCode)) {
      Log.w(TAG, "Controller isn't allowed to call command, commandCode=" + commandCode);
      return null;
    }
    return iSession;
  }

  /** Returns session interface if the controller can send the custom command. */
  @Nullable IMediaSession getSessionInterfaceWithSessionCommandIfAble(SessionCommand command) {
    checkArgument(command.commandCode == SessionCommand.COMMAND_CODE_CUSTOM);
    if (!sessionCommands.contains(command)
        && !CommandButton.isPredefinedCustomCommandButtonCode(command.customAction)) {
      Log.w(TAG, "Controller isn't allowed to call custom session command:" + command.customAction);
      return null;
    }
    return iSession;
  }

  private int getSessionInterfaceVersion() {
    return checkNotNull(connectedToken).getInterfaceVersion();
  }

  void notifyPeriodicSessionPositionInfoChanged(SessionPositionInfo sessionPositionInfo) {
    if (!isConnected()) {
      return;
    }
    updateSessionPositionInfoIfNeeded(sessionPositionInfo);
  }

  <T> void setFutureResult(int seq, T futureResult) {
    // Don't set the future result on the application looper so that the result can be obtained by a
    // blocking future.get() on the application looper. But post a message to remove the pending
    // masking operation on the application looper to ensure it's executed in order with other
    // updates sent to the application looper.
    sequencedFutureManager.setFutureResult(seq, futureResult);
    getInstance()
        .runOnApplicationLooper(() -> {
          pendingMaskingSequencedFutureNumbers.remove(seq);
          pendingCustomActionProgressListeners.delete(seq);
          if (connectedToken != null
              && connectedToken.getInterfaceVersion() < 5
              && pendingMaskingSequencedFutureNumbers.isEmpty()) {
            // Older session versions didn't reliably send a final PlayerInfo update. As a
            // fallback, assume no actual final update is coming after 500ms.
            fallbackPlaybackInfoUpdateHandler.postDelayed(
                () -> {
                  if (pendingPlayerInfo != null) {
                    onPlayerInfoChanged(pendingPlayerInfo, BundlingExclusions.NONE);
                  }
                },
                500);
          }
        });
  }

  void onConnected(ConnectionState result) {
    if (iSession != null) {
      Log.e(
          TAG,
          "Cannot be notified about the connection result many times."
              + " Probably a bug or malicious app.");
      getInstance().release();
      return;
    }
    iSession = result.sessionBinder;
    playerInfo = result.playerInfo;
    sessionActivity = result.sessionActivity;
    sessionCommands = result.sessionCommands;
    playerCommandsFromSession = result.playerCommandsFromSession;
    playerCommandsFromPlayer = result.playerCommandsFromPlayer;
    intersectedPlayerCommands =
        createIntersectedCommandsWithControllerOverrides(
            playerCommandsFromSession, playerCommandsFromPlayer);
    customLayoutOriginal = result.customLayout;
    mediaButtonPreferencesOriginal = result.mediaButtonPreferences;
    resolvedMediaButtonPreferences =
        resolveMediaButtonPreferences(
            mediaButtonPreferencesOriginal,
            customLayoutOriginal,
            sessionCommands,
            intersectedPlayerCommands,
            result.sessionExtras);
    resolvedCustomLayout =
        resolveCustomLayout(
            resolvedMediaButtonPreferences,
            customLayoutOriginal,
            result.sessionExtras,
            sessionCommands,
            intersectedPlayerCommands,
            result.sessionInterfaceVersion);
    ImmutableMap.Builder<String, CommandButton> commandButtonsForMediaItems =
        new ImmutableMap.Builder<>();
    for (int i = 0; i < result.commandButtonsForMediaItems.size(); i++) {
      CommandButton commandButton = result.commandButtonsForMediaItems.get(i);
      if (commandButton.sessionCommand != null
          && commandButton.sessionCommand.commandCode == SessionCommand.COMMAND_CODE_CUSTOM) {
        commandButtonsForMediaItems.put(commandButton.sessionCommand.customAction, commandButton);
      }
    }
    commandButtonsForMediaItemsMap = commandButtonsForMediaItems.buildOrThrow();
    MediaSession.Token platformToken =
        result.platformToken == null ? token.getPlatformToken() : result.platformToken;
    if (platformToken != null) {
      platformController = new android.media.session.MediaController(context, platformToken);
    }
    try {
      // Implementation for the local binder is no-op,
      // so can be used without worrying about deadlock.
      result.sessionBinder.asBinder().linkToDeath(deathRecipient, 0);
    } catch (RemoteException e) {
      getInstance().release();
      return;
    }
    connectedToken =
        new SessionToken(
            token.getUid(),
            SessionToken.TYPE_SESSION,
            result.libraryVersion,
            result.sessionInterfaceVersion,
            token.getOriginalPackageName(),
            result.sessionBinder,
            result.tokenExtras,
            platformToken,
            result.packageNameOverride);
    sessionExtras = result.sessionExtras;
    getInstance().notifyAccepted();
  }

  private void sendControllerResult(int seq, SessionResult result) {
    IMediaSession iSession = this.iSession;
    if (iSession == null) {
      return;
    }
    try {
      iSession.onControllerResult(controllerStub, seq, result.toBundle());
    } catch (RemoteException e) {
      Log.w(TAG, "Error in sending");
    }
  }

  private void sendControllerResultWhenReady(int seq, ListenableFuture<SessionResult> future) {
    future.addListener(
        () -> {
          SessionResult result;
          try {
            result = checkNotNull(future.get(), "SessionResult must not be null");
          } catch (CancellationException e) {
            Log.w(TAG, "Session operation cancelled", e);
            result = new SessionResult(SessionResult.RESULT_INFO_SKIPPED);
          } catch (ExecutionException | InterruptedException e) {
            Log.w(TAG, "Session operation failed", e);
            result = new SessionResult(ERROR_UNKNOWN);
          }
          sendControllerResult(seq, result);
        },
        MoreExecutors.directExecutor());
  }

  void onCustomCommand(int seq, SessionCommand command, Bundle args) {
    if (!isConnected()) {
      return;
    }
    getInstance()
        .notifyControllerListener(listener -> {
          ListenableFuture<SessionResult> future =
              checkNotNull(
                  listener.onCustomCommand(getInstance(), command, args),
                  "ControllerCallback#onCustomCommand() must not return null");
          sendControllerResultWhenReady(seq, future);
        });
  }

  void onCustomCommandProgressUpdate(
      int customActionFutureSequence, SessionCommand command, Bundle args, Bundle progressData) {
    if (!isConnected()) {
      return;
    }
    @Nullable ProgressListener progressListener =
        pendingCustomActionProgressListeners.get(customActionFutureSequence);
    if (progressListener != null) {
      progressListener.onProgress(getInstance(), command, args, progressData);
    }
  }

  void onPlayerInfoChanged(PlayerInfo newPlayerInfo, BundlingExclusions bundlingExclusions) {
    if (!isConnected()) {
      return;
    }
    boolean keepOldUnmuteVolumeForMutedSessions = getSessionInterfaceVersion() < 6;
    if (pendingPlayerInfo != null) {
      pendingPlayerInfo =
          mergePlayerInfo(
              pendingPlayerInfo,
              newPlayerInfo,
              bundlingExclusions,
              intersectedPlayerCommands,
              keepOldUnmuteVolumeForMutedSessions,
              checkNotNull(connectedToken));
      if (pendingMaskingSequencedFutureNumbers.isEmpty()) {
        // Finish masking.
        newPlayerInfo = pendingPlayerInfo;
        bundlingExclusions = BundlingExclusions.NONE;
        pendingPlayerInfo = null;
      } else {
        // We are still waiting for all pending masking operations to be handled.
        return;
      }
    }
    PlayerInfo oldPlayerInfo = playerInfo;
    // Assigning class variable now so that all getters called from listeners see the updated value.
    // But we need to use a local final variable to ensure listeners get consistent parameters.
    playerInfo =
        mergePlayerInfo(
            oldPlayerInfo,
            newPlayerInfo,
            /* newBundlingExclusions= */ bundlingExclusions,
            intersectedPlayerCommands,
            keepOldUnmuteVolumeForMutedSessions,
            checkNotNull(connectedToken));
    PlayerInfo finalPlayerInfo = playerInfo;

    // Discontinuity events are only emitted if both timelines are not empty, or if it's a seek
    // discontinuity which is emitted even when the player is empty.
    boolean seekOrNonEmptyTimeline =
        finalPlayerInfo.discontinuityReason == DISCONTINUITY_REASON_SEEK
            || (!oldPlayerInfo.timeline.isEmpty() && !finalPlayerInfo.timeline.isEmpty());
    @Player.DiscontinuityReason
    @Nullable Integer positionDiscontinuityReason =
        (seekOrNonEmptyTimeline
                && (!oldPlayerInfo.oldPositionInfo.equals(finalPlayerInfo.oldPositionInfo)
                    || !oldPlayerInfo.newPositionInfo.equals(finalPlayerInfo.newPositionInfo)))
            ? finalPlayerInfo.discontinuityReason
            : null;

    boolean areMediaItemsEqual =
        Objects.equals(oldPlayerInfo.getCurrentMediaItem(), finalPlayerInfo.getCurrentMediaItem());
    @Player.MediaItemTransitionReason
    @Nullable Integer mediaItemTransitionReason =
        !areMediaItemsEqual ? finalPlayerInfo.mediaItemTransitionReason : null;
    if (areMediaItemsEqual
        && positionDiscontinuityReason != null
        && (positionDiscontinuityReason == DISCONTINUITY_REASON_AUTO_TRANSITION
            || positionDiscontinuityReason == DISCONTINUITY_REASON_SEEK)) {
      if (oldPlayerInfo.newPositionInfo.mediaItemIndex
          != finalPlayerInfo.newPositionInfo.mediaItemIndex) {
        mediaItemTransitionReason =
            positionDiscontinuityReason == DISCONTINUITY_REASON_AUTO_TRANSITION
                ? MEDIA_ITEM_TRANSITION_REASON_AUTO
                : MEDIA_ITEM_TRANSITION_REASON_SEEK;
      } else if (oldPlayerInfo.repeatMode != REPEAT_MODE_OFF
          && positionDiscontinuityReason == DISCONTINUITY_REASON_AUTO_TRANSITION
          && oldPlayerInfo.oldPositionInfo.adGroupIndex == C.INDEX_UNSET
          && finalPlayerInfo.newPositionInfo.adGroupIndex == C.INDEX_UNSET) {
        mediaItemTransitionReason = MEDIA_ITEM_TRANSITION_REASON_REPEAT;
      }
    }

    @Player.TimelineChangeReason
    @Nullable Integer timelineChangeReason =
        !oldPlayerInfo.timeline.equals(finalPlayerInfo.timeline)
            ? finalPlayerInfo.timelineChangeReason
            : null;

    @Player.PlayWhenReadyChangeReason
    @Nullable Integer playWhenReadyChangeReason =
        oldPlayerInfo.playWhenReadyChangeReason != finalPlayerInfo.playWhenReadyChangeReason
                || oldPlayerInfo.playWhenReady != finalPlayerInfo.playWhenReady
            ? finalPlayerInfo.playWhenReadyChangeReason
            : null;

    boolean hasPeriodChangedForTracks =
        hasPendingPeriodTransitionForTracks
            || hasPeriodChanged(
                oldPlayerInfo,
                finalPlayerInfo,
                positionDiscontinuityReason,
                mediaItemTransitionReason);
    hasPendingPeriodTransitionForTracks = false;

    notifyPlayerInfoListenersWithReasons(
        oldPlayerInfo,
        finalPlayerInfo,
        timelineChangeReason,
        playWhenReadyChangeReason,
        positionDiscontinuityReason,
        mediaItemTransitionReason,
        hasPeriodChangedForTracks);
  }

  private static boolean hasPeriodChanged(
      PlayerInfo oldPlayerInfo,
      PlayerInfo newPlayerInfo,
      @Player.DiscontinuityReason @Nullable Integer positionDiscontinuityReason,
      @Player.MediaItemTransitionReason @Nullable Integer mediaItemTransitionReason) {
    if (positionDiscontinuityReason == null) {
      return false;
    }
    if (mediaItemTransitionReason != null) {
      return true;
    }
    PositionInfo oldPositionInfo = oldPlayerInfo.sessionPositionInfo.positionInfo;
    PositionInfo newPositionInfo = newPlayerInfo.sessionPositionInfo.positionInfo;
    if (oldPositionInfo.adGroupIndex != newPositionInfo.adGroupIndex
        || oldPositionInfo.adIndexInAdGroup != newPositionInfo.adIndexInAdGroup) {
      return true;
    }
    @Nullable String oldPeriodUid = getPeriodUid(oldPlayerInfo);
    @Nullable String newPeriodUid = getPeriodUid(newPlayerInfo);
    if (oldPeriodUid != null && newPeriodUid != null) {
      return !oldPeriodUid.equals(newPeriodUid);
    }
    return oldPositionInfo.mediaItemIndex != newPositionInfo.mediaItemIndex
        || oldPositionInfo.periodIndex != newPositionInfo.periodIndex;
  }

  private static @Nullable String getPeriodUid(PlayerInfo playerInfo) {
    int periodIndex = playerInfo.sessionPositionInfo.positionInfo.periodIndex;
    if (periodIndex < 0 || periodIndex >= playerInfo.timeline.getPeriodCount()) {
      return null;
    }
    Object periodUid = playerInfo.timeline.getUidOfPeriod(periodIndex);
    return periodUid instanceof String ? (String) periodUid : null;
  }

  @SuppressWarnings("deprecation") // Calling deprecated listener method.
  void onAvailableCommandsChangedFromSession(
      SessionCommands sessionCommands, Commands playerCommands) {
    if (!isConnected()) {
      return;
    }
    boolean playerCommandsChanged = !Objects.equals(playerCommandsFromSession, playerCommands);
    boolean sessionCommandsChanged = !Objects.equals(this.sessionCommands, sessionCommands);
    if (!playerCommandsChanged && !sessionCommandsChanged) {
      return;
    }
    this.sessionCommands = sessionCommands;
    boolean intersectedPlayerCommandsChanged = false;
    if (playerCommandsChanged) {
      playerCommandsFromSession = playerCommands;
      Commands prevIntersectedPlayerCommands = intersectedPlayerCommands;
      intersectedPlayerCommands =
          createIntersectedCommandsWithControllerOverrides(
              playerCommandsFromSession, playerCommandsFromPlayer);
      intersectedPlayerCommandsChanged =
          !Objects.equals(intersectedPlayerCommands, prevIntersectedPlayerCommands);
    }
    boolean mediaButtonPreferencesChanged = false;
    boolean customLayoutChanged = false;
    if (sessionCommandsChanged || intersectedPlayerCommandsChanged) {
      ImmutableList<CommandButton> oldMediaButtonPreferences = resolvedMediaButtonPreferences;
      ImmutableList<CommandButton> oldCustomLayout = resolvedCustomLayout;
      resolvedMediaButtonPreferences =
          resolveMediaButtonPreferences(
              mediaButtonPreferencesOriginal,
              customLayoutOriginal,
              sessionCommands,
              intersectedPlayerCommands,
              sessionExtras);
      resolvedCustomLayout =
          resolveCustomLayout(
              resolvedMediaButtonPreferences,
              customLayoutOriginal,
              sessionExtras,
              sessionCommands,
              intersectedPlayerCommands);
      mediaButtonPreferencesChanged =
          !resolvedMediaButtonPreferences.equals(oldMediaButtonPreferences);
      customLayoutChanged = !resolvedCustomLayout.equals(oldCustomLayout);
    }
    if (intersectedPlayerCommandsChanged) {
      listeners.sendEvent(
          /* eventFlag= */ Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
          listener -> listener.onAvailableCommandsChanged(intersectedPlayerCommands));
    }
    if (sessionCommandsChanged) {
      getInstance()
          .notifyControllerListener(listener ->
              listener.onAvailableSessionCommandsChanged(getInstance(), sessionCommands));
    }
    if (customLayoutChanged) {
      getInstance()
          .notifyControllerListener(
              listener -> listener.onCustomLayoutChanged(getInstance(), resolvedCustomLayout));
    }
    if (mediaButtonPreferencesChanged) {
      getInstance()
          .notifyControllerListener(listener ->
              listener.onMediaButtonPreferencesChanged(
                  getInstance(), resolvedMediaButtonPreferences));
    }
  }

  @SuppressWarnings("deprecation") // Calling deprecated listener method.
  void onAvailableCommandsChangedFromPlayer(Commands commandsFromPlayer) {
    if (!isConnected()) {
      return;
    }
    if (Objects.equals(playerCommandsFromPlayer, commandsFromPlayer)) {
      return;
    }
    playerCommandsFromPlayer = commandsFromPlayer;
    Commands prevIntersectedPlayerCommands = intersectedPlayerCommands;
    intersectedPlayerCommands =
        createIntersectedCommandsWithControllerOverrides(
            playerCommandsFromSession, playerCommandsFromPlayer);
    boolean intersectedPlayerCommandsChanged =
        !Objects.equals(intersectedPlayerCommands, prevIntersectedPlayerCommands);
    boolean mediaButtonPreferencesChanged = false;
    boolean customLayoutChanged = false;
    if (intersectedPlayerCommandsChanged) {
      ImmutableList<CommandButton> oldMediaButtonPreferences = resolvedMediaButtonPreferences;
      ImmutableList<CommandButton> oldCustomLayout = resolvedCustomLayout;
      resolvedMediaButtonPreferences =
          resolveMediaButtonPreferences(
              mediaButtonPreferencesOriginal,
              customLayoutOriginal,
              sessionCommands,
              intersectedPlayerCommands,
              sessionExtras);
      resolvedCustomLayout =
          resolveCustomLayout(
              resolvedMediaButtonPreferences,
              customLayoutOriginal,
              sessionExtras,
              sessionCommands,
              intersectedPlayerCommands);
      mediaButtonPreferencesChanged =
          !resolvedMediaButtonPreferences.equals(oldMediaButtonPreferences);
      customLayoutChanged = !resolvedCustomLayout.equals(oldCustomLayout);
      listeners.sendEvent(
          /* eventFlag= */ Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
          listener -> listener.onAvailableCommandsChanged(intersectedPlayerCommands));
    }
    if (customLayoutChanged) {
      getInstance()
          .notifyControllerListener(
              listener -> listener.onCustomLayoutChanged(getInstance(), resolvedCustomLayout));
    }
    if (mediaButtonPreferencesChanged) {
      getInstance()
          .notifyControllerListener(listener ->
              listener.onMediaButtonPreferencesChanged(
                  getInstance(), resolvedMediaButtonPreferences));
    }
  }

  @SuppressWarnings("deprecation") // Calling deprecated listener methods.
  void onSetCustomLayout(int seq, List<CommandButton> layout) {
    if (!isConnected()) {
      return;
    }
    ImmutableList<CommandButton> oldMediaButtonPreferences = resolvedMediaButtonPreferences;
    ImmutableList<CommandButton> oldCustomLayout = resolvedCustomLayout;
    customLayoutOriginal = ImmutableList.copyOf(layout);
    resolvedMediaButtonPreferences =
        resolveMediaButtonPreferences(
            mediaButtonPreferencesOriginal,
            layout,
            sessionCommands,
            intersectedPlayerCommands,
            sessionExtras);
    resolvedCustomLayout =
        resolveCustomLayout(
            resolvedMediaButtonPreferences,
            layout,
            sessionExtras,
            sessionCommands,
            intersectedPlayerCommands);
    boolean mediaButtonPreferencesChanged =
        !resolvedMediaButtonPreferences.equals(oldMediaButtonPreferences);
    boolean customLayoutChanged = !resolvedCustomLayout.equals(oldCustomLayout);
    getInstance()
        .notifyControllerListener(listener -> {
          ListenableFuture<SessionResult> future =
              checkNotNull(
                  listener.onSetCustomLayout(getInstance(), resolvedCustomLayout),
                  "MediaController.Listener#onSetCustomLayout() must not return null");
          if (customLayoutChanged) {
            listener.onCustomLayoutChanged(getInstance(), resolvedCustomLayout);
          }
          if (mediaButtonPreferencesChanged) {
            listener.onMediaButtonPreferencesChanged(getInstance(), resolvedMediaButtonPreferences);
          }
          sendControllerResultWhenReady(seq, future);
        });
  }

  @SuppressWarnings("deprecation") // Calling deprecated listener methods.
  void onSetMediaButtonPreferences(int seq, List<CommandButton> mediaButtonPreferences) {
    if (!isConnected()) {
      return;
    }
    ImmutableList<CommandButton> oldMediaButtonPreferences = resolvedMediaButtonPreferences;
    ImmutableList<CommandButton> oldCustomLayout = resolvedCustomLayout;
    mediaButtonPreferencesOriginal = ImmutableList.copyOf(mediaButtonPreferences);
    resolvedMediaButtonPreferences =
        resolveMediaButtonPreferences(
            mediaButtonPreferences,
            customLayoutOriginal,
            sessionCommands,
            intersectedPlayerCommands,
            sessionExtras);
    resolvedCustomLayout =
        resolveCustomLayout(
            resolvedMediaButtonPreferences,
            customLayoutOriginal,
            sessionExtras,
            sessionCommands,
            intersectedPlayerCommands);
    boolean mediaButtonPreferencesChanged =
        !resolvedMediaButtonPreferences.equals(oldMediaButtonPreferences);
    boolean customLayoutChanged = !resolvedCustomLayout.equals(oldCustomLayout);
    getInstance()
        .notifyControllerListener(listener -> {
          ListenableFuture<SessionResult> future =
              checkNotNull(
                  listener.onSetCustomLayout(getInstance(), resolvedCustomLayout),
                  "MediaController.Listener#onSetCustomLayout() must not return null");
          if (customLayoutChanged) {
            listener.onCustomLayoutChanged(getInstance(), resolvedCustomLayout);
          }
          if (mediaButtonPreferencesChanged) {
            listener.onMediaButtonPreferencesChanged(getInstance(), resolvedMediaButtonPreferences);
          }
          sendControllerResultWhenReady(seq, future);
        });
  }

  @SuppressWarnings("deprecation") // Calling deprecated listener method.
  public void onExtrasChanged(Bundle extras) {
    if (!isConnected()) {
      return;
    }
    ImmutableList<CommandButton> oldMediaButtonPreferences = resolvedMediaButtonPreferences;
    ImmutableList<CommandButton> oldCustomLayout = resolvedCustomLayout;
    sessionExtras = extras;
    resolvedMediaButtonPreferences =
        resolveMediaButtonPreferences(
            mediaButtonPreferencesOriginal,
            customLayoutOriginal,
            sessionCommands,
            intersectedPlayerCommands,
            sessionExtras);
    resolvedCustomLayout =
        resolveCustomLayout(
            resolvedMediaButtonPreferences,
            customLayoutOriginal,
            sessionExtras,
            sessionCommands,
            intersectedPlayerCommands);
    boolean mediaButtonPreferencesChanged =
        !resolvedMediaButtonPreferences.equals(oldMediaButtonPreferences);
    boolean customLayoutChanged = !resolvedCustomLayout.equals(oldCustomLayout);
    getInstance()
        .notifyControllerListener(listener -> {
          listener.onExtrasChanged(getInstance(), extras);
          if (customLayoutChanged) {
            listener.onCustomLayoutChanged(getInstance(), resolvedCustomLayout);
          }
          if (mediaButtonPreferencesChanged) {
            listener.onMediaButtonPreferencesChanged(getInstance(), resolvedMediaButtonPreferences);
          }
        });
  }

  public void onSetSessionActivity(int seq, @Nullable PendingIntent sessionActivity) {
    if (!isConnected() || Objects.equals(this.sessionActivity, sessionActivity)) {
      return;
    }
    this.sessionActivity = sessionActivity;
    getInstance()
        .notifyControllerListener(
            listener -> listener.onSessionActivityChanged(getInstance(), sessionActivity));
  }

  public void onError(int seq, SessionError sessionError) {
    if (!isConnected()) {
      return;
    }
    getInstance()
        .notifyControllerListener(listener -> listener.onError(getInstance(), sessionError));
  }

  public void onSurfaceSizeChanged(int width, int height) {
    if (surfaceSize.getWidth() != width || surfaceSize.getHeight() != height) {
      surfaceSize = new Size(width, height);
      listeners.sendEvent(
          /* eventFlag= */ Player.EVENT_SURFACE_SIZE_CHANGED,
          listener -> listener.onSurfaceSizeChanged(width, height));
    }
  }

  public void onRenderedFirstFrame() {
    listeners.sendEvent(
        /* eventFlag= */ Player.EVENT_RENDERED_FIRST_FRAME, Listener::onRenderedFirstFrame);
  }

  protected void notifyPlatformControllerAboutMedia3ChangeRequest() {
    if (SDK_INT >= 31 && platformController != null) {
      // Ensure the platform session gets allow-listed to start a foreground service after receiving
      // the play command.
      platformController
          .getTransportControls()
          .sendCustomAction(MediaConstants.SESSION_COMMAND_MEDIA3_CHANGE_REQUEST, /* args= */ null);
    }
  }

  private void updateSessionPositionInfoIfNeeded(SessionPositionInfo sessionPositionInfo) {
    if (pendingMaskingSequencedFutureNumbers.isEmpty()
        && playerInfo.sessionPositionInfo.eventTimeMs < sessionPositionInfo.eventTimeMs) {
      if (!MediaUtils.areSessionPositionInfosInSamePeriodOrAd(
          sessionPositionInfo, playerInfo.sessionPositionInfo)) {
        // MediaSessionImpl before version 1.0.2 has a bug that may send position info updates for
        // new periods too early. Ignore these updates to avoid an inconsistent state (see
        // [internal b/277301159]).
        return;
      }
      playerInfo = playerInfo.copyWithSessionPositionInfo(sessionPositionInfo);
    }
  }

  @Player.RepeatMode
  private static int convertRepeatModeForNavigation(@Player.RepeatMode int repeatMode) {
    return repeatMode == REPEAT_MODE_ONE ? REPEAT_MODE_OFF : repeatMode;
  }

  private boolean isPlayerCommandAvailable(@Player.Command int command) {
    if (!intersectedPlayerCommands.contains(command)) {
      Log.w(TAG, "Controller isn't allowed to call command= " + command);
      return false;
    }
    return true;
  }

  private PlayerInfo maskPositionInfo(
      PlayerInfo playerInfo, Timeline timeline, PeriodInfo periodInfo) {
    int oldPeriodIndex = playerInfo.sessionPositionInfo.positionInfo.periodIndex;
    int newPeriodIndex = periodInfo.index;
    Period oldPeriod = new Period();
    timeline.getPeriod(oldPeriodIndex, oldPeriod);
    Period newPeriod = new Period();
    timeline.getPeriod(newPeriodIndex, newPeriod);
    boolean playingPeriodChanged = oldPeriodIndex != newPeriodIndex;
    long newPositionUs = periodInfo.periodPositionUs;
    long oldPositionUs = Util.msToUs(getCurrentPosition()) - oldPeriod.getPositionInWindowUs();

    if (!playingPeriodChanged && newPositionUs == oldPositionUs) {
      // Period position remains unchanged.
      return playerInfo;
    }

    checkState(playerInfo.sessionPositionInfo.positionInfo.adGroupIndex == C.INDEX_UNSET);

    PositionInfo oldPositionInfo =
        new PositionInfo(
            /* windowUid= */ null,
            oldPeriod.windowIndex,
            playerInfo.sessionPositionInfo.positionInfo.mediaItem,
            /* periodUid= */ null,
            oldPeriodIndex,
            /* positionMs= */ usToMs(oldPeriod.positionInWindowUs + oldPositionUs),
            /* contentPositionMs= */ usToMs(oldPeriod.positionInWindowUs + oldPositionUs),
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);

    timeline.getPeriod(newPeriodIndex, newPeriod);
    Window newWindow = new Window();
    timeline.getWindow(newPeriod.windowIndex, newWindow);
    long positionInWindowMs = usToMs(newPeriod.positionInWindowUs + newPositionUs);
    PositionInfo newPositionInfo =
        new PositionInfo(
            /* windowUid= */ null,
            newPeriod.windowIndex,
            newWindow.mediaItem,
            /* periodUid= */ null,
            newPeriodIndex,
            /* positionMs= */ positionInWindowMs,
            /* contentPositionMs= */ positionInWindowMs,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    playerInfo =
        playerInfo.copyWithPositionInfos(
            oldPositionInfo, newPositionInfo, DISCONTINUITY_REASON_SEEK);

    if (playingPeriodChanged || newPositionUs < oldPositionUs) {
      // The playing period changes or a backwards seek within the playing period occurs.
      playerInfo =
          playerInfo.copyWithSessionPositionInfo(
              new SessionPositionInfo(
                  newPositionInfo,
                  /* isPlayingAd= */ false,
                  /* eventTimeMs= */ SystemClock.elapsedRealtime(),
                  newWindow.getDurationMs(),
                  /* bufferedPositionMs= */ positionInWindowMs,
                  /* bufferedPercentage= */ calculateBufferedPercentage(
                      positionInWindowMs, newWindow.getDurationMs()),
                  /* totalBufferedDurationMs= */ 0,
                  /* currentLiveOffsetMs= */ C.TIME_UNSET,
                  /* contentDurationMs= */ C.TIME_UNSET,
                  /* contentBufferedPositionMs= */ positionInWindowMs));
    } else {
      // A forward seek within the playing period (timeline did not change).
      long maskedTotalBufferedDurationUs =
          max(
              0,
              Util.msToUs(playerInfo.sessionPositionInfo.totalBufferedDurationMs)
                  - (newPositionUs - oldPositionUs));
      long maskedBufferedPositionInWindowMs =
          usToMs(newPeriod.positionInWindowUs + newPositionUs + maskedTotalBufferedDurationUs);

      playerInfo =
          playerInfo.copyWithSessionPositionInfo(
              new SessionPositionInfo(
                  newPositionInfo,
                  /* isPlayingAd= */ false,
                  /* eventTimeMs= */ SystemClock.elapsedRealtime(),
                  newWindow.getDurationMs(),
                  /* bufferedPositionMs= */ maskedBufferedPositionInWindowMs,
                  /* bufferedPercentage= */ calculateBufferedPercentage(
                      maskedBufferedPositionInWindowMs, newWindow.getDurationMs()),
                  /* totalBufferedDurationMs= */ usToMs(maskedTotalBufferedDurationUs),
                  /* currentLiveOffsetMs= */ C.TIME_UNSET,
                  /* contentDurationMs= */ C.TIME_UNSET,
                  /* contentBufferedPositionMs= */ maskedBufferedPositionInWindowMs));
    }
    return playerInfo;
  }

  private @Nullable PeriodInfo getPeriodInfo(
      Timeline timeline, int windowIndex, long windowPositionMs) {
    if (timeline.isEmpty()) {
      return null;
    }
    Window window = new Window();
    Period period = new Period();
    if (windowIndex == C.INDEX_UNSET || windowIndex >= timeline.getWindowCount()) {
      // Use default position of timeline if window index still unset or if a previous initial seek
      // now turns out to be invalid.
      windowIndex = timeline.getFirstWindowIndex(getShuffleModeEnabled());
      windowPositionMs = timeline.getWindow(windowIndex, window).getDefaultPositionMs();
    }
    return getPeriodInfo(timeline, window, period, windowIndex, Util.msToUs(windowPositionMs));
  }

  private static @Nullable PeriodInfo getPeriodInfo(
      Timeline timeline, Window window, Period period, int windowIndex, long windowPositionUs) {
    checkElementIndex(windowIndex, timeline.getWindowCount());
    timeline.getWindow(windowIndex, window);
    if (windowPositionUs == C.TIME_UNSET) {
      windowPositionUs = window.getDefaultPositionUs();
      if (windowPositionUs == C.TIME_UNSET) {
        return null;
      }
    }
    int periodIndex = window.firstPeriodIndex;
    timeline.getPeriod(periodIndex, period);
    while (periodIndex < window.lastPeriodIndex
        && period.positionInWindowUs != windowPositionUs
        && timeline.getPeriod(periodIndex + 1, period).positionInWindowUs <= windowPositionUs) {
      periodIndex++;
    }
    timeline.getPeriod(periodIndex, period);
    long periodPositionUs = windowPositionUs - period.positionInWindowUs;
    return new PeriodInfo(periodIndex, periodPositionUs);
  }

  private static int getCurrentMediaItemIndexInternal(PlayerInfo playerInfo) {
    return playerInfo.sessionPositionInfo.positionInfo.mediaItemIndex;
  }

  private static PlayerInfo maskTimelineAndPositionInfo(
      PlayerInfo playerInfo,
      Timeline timeline,
      int newMediaItemIndex,
      int newPeriodIndex,
      long newPositionMs,
      long newContentPositionMs,
      int discontinuityReason) {
    PositionInfo newPositionInfo =
        new PositionInfo(
            /* windowUid= */ null,
            newMediaItemIndex,
            timeline.getWindow(newMediaItemIndex, new Window()).mediaItem,
            /* periodUid= */ null,
            newPeriodIndex,
            newPositionMs,
            newContentPositionMs,
            playerInfo.sessionPositionInfo.positionInfo.adGroupIndex,
            playerInfo.sessionPositionInfo.positionInfo.adIndexInAdGroup);
    return maskTimelineAndPositionInfo(
        playerInfo,
        timeline,
        newPositionInfo,
        new SessionPositionInfo(
            newPositionInfo,
            playerInfo.sessionPositionInfo.isPlayingAd,
            /* eventTimeMs= */ SystemClock.elapsedRealtime(),
            playerInfo.sessionPositionInfo.durationMs,
            playerInfo.sessionPositionInfo.bufferedPositionMs,
            playerInfo.sessionPositionInfo.bufferedPercentage,
            playerInfo.sessionPositionInfo.totalBufferedDurationMs,
            playerInfo.sessionPositionInfo.currentLiveOffsetMs,
            playerInfo.sessionPositionInfo.contentDurationMs,
            playerInfo.sessionPositionInfo.contentBufferedPositionMs),
        discontinuityReason);
  }

  private static PlayerInfo maskTimelineAndPositionInfo(
      PlayerInfo playerInfo,
      Timeline timeline,
      PositionInfo newPositionInfo,
      SessionPositionInfo newSessionPositionInfo,
      int discontinuityReason) {
    playerInfo =
        new PlayerInfo.Builder(playerInfo)
            .setTimeline(timeline)
            .setOldPositionInfo(playerInfo.sessionPositionInfo.positionInfo)
            .setNewPositionInfo(newPositionInfo)
            .setSessionPositionInfo(newSessionPositionInfo)
            .setDiscontinuityReason(discontinuityReason)
            .build();
    return playerInfo;
  }

  private static Period getPeriodWithNewWindowIndex(
      Timeline timeline, int periodIndex, int windowIndex) {
    Period period = new Period();
    timeline.getPeriod(periodIndex, period, /* setIds= */ true);
    period.windowIndex = windowIndex;
    return period;
  }

  private static int getNewPeriodIndexWithoutRemovedPeriods(
      Timeline timeline, int oldPeriodIndex, int fromIndex, int toIndex) {
    if (oldPeriodIndex == C.INDEX_UNSET) {
      return oldPeriodIndex;
    }
    int newPeriodIndex = oldPeriodIndex;
    for (int i = fromIndex; i < toIndex; i++) {
      Window window = new Window();
      timeline.getWindow(i, window);
      int size = window.lastPeriodIndex - window.firstPeriodIndex + 1;
      newPeriodIndex -= size;
    }
    return newPeriodIndex;
  }

  private static Window createNewWindow(MediaItem mediaItem) {
    return new Window()
        .set(
            /* uid= */ 0,
            mediaItem,
            /* manifest= */ null,
            /* presentationStartTimeMs= */ 0,
            /* windowStartTimeMs= */ 0,
            /* elapsedRealtimeEpochOffsetMs= */ 0,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* liveConfiguration= */ null,
            /* defaultPositionUs= */ 0,
            /* durationUs= */ C.TIME_UNSET,
            /* firstPeriodIndex= */ C.INDEX_UNSET,
            /* lastPeriodIndex= */ C.INDEX_UNSET,
            /* positionInFirstPeriodUs= */ 0);
  }

  private static Period createNewPeriod(int windowIndex) {
    return new Period()
        .set(
            /* id= */ null,
            /* uid= */ null,
            windowIndex,
            /* durationUs= */ C.TIME_UNSET,
            /* positionInWindowUs= */ 0,
            /* adPlaybackState= */ AdPlaybackState.NONE,
            /* isPlaceholder= */ true,
            /* originalDurationUs= */ C.TIME_UNSET);
  }

  private static void rebuildPeriods(
      Timeline oldTimeline, List<Window> newWindows, List<Period> newPeriods) {
    for (int i = 0; i < newWindows.size(); i++) {
      Window window = newWindows.get(i);
      int firstPeriodIndex = window.firstPeriodIndex;
      int lastPeriodIndex = window.lastPeriodIndex;
      if (firstPeriodIndex == C.INDEX_UNSET || lastPeriodIndex == C.INDEX_UNSET) {
        window.firstPeriodIndex = newPeriods.size();
        window.lastPeriodIndex = newPeriods.size();
        newPeriods.add(createNewPeriod(i));
      } else {
        window.firstPeriodIndex = newPeriods.size();
        window.lastPeriodIndex = newPeriods.size() + (lastPeriodIndex - firstPeriodIndex);
        for (int j = firstPeriodIndex; j <= lastPeriodIndex; j++) {
          newPeriods.add(
              getPeriodWithNewWindowIndex(oldTimeline, /* periodIndex= */ j, /* windowIndex= */ i));
        }
      }
    }
  }

  private static int resolveSubsequentMediaItemIndex(
      @Player.RepeatMode int repeatMode,
      boolean shuffleModeEnabled,
      int oldMediaItemIndex,
      Timeline oldTimeline,
      int fromIndex,
      int toIndex) {
    int newMediaItemIndex = C.INDEX_UNSET;
    int maxIterations = oldTimeline.getWindowCount();
    for (int i = 0; i < maxIterations; i++) {
      oldMediaItemIndex =
          oldTimeline.getNextWindowIndex(oldMediaItemIndex, repeatMode, shuffleModeEnabled);
      if (oldMediaItemIndex == C.INDEX_UNSET) {
        // We've reached the end of the old timeline.
        break;
      }
      if (oldMediaItemIndex < fromIndex || oldMediaItemIndex >= toIndex) {
        newMediaItemIndex = oldMediaItemIndex;
        break;
      }
    }
    return newMediaItemIndex;
  }

  private static ImmutableList<CommandButton> resolveMediaButtonPreferences(
      List<CommandButton> mediaButtonPreferences,
      List<CommandButton> customLayout,
      SessionCommands sessionCommands,
      Player.Commands playerCommands,
      Bundle sessionExtras) {
    List<CommandButton> resolvedButtons = mediaButtonPreferences;
    if (resolvedButtons.isEmpty()) {
      resolvedButtons =
          CommandButton.getMediaButtonPreferencesFromCustomLayout(
              customLayout, playerCommands, sessionExtras);
    }
    return CommandButton.copyWithUnavailableButtonsDisabled(
        resolvedButtons, sessionCommands, playerCommands);
  }

  private ImmutableList<CommandButton> resolveCustomLayout(
      List<CommandButton> mediaButtonPreferences,
      List<CommandButton> customLayoutOriginal,
      Bundle sessionExtras,
      SessionCommands sessionCommands,
      Player.Commands playerCommands) {
    return resolveCustomLayout(
        mediaButtonPreferences,
        customLayoutOriginal,
        sessionExtras,
        sessionCommands,
        playerCommands,
        getSessionInterfaceVersion());
  }

  @SuppressWarnings("deprecation") // Reading deprecated slot reservation extras.
  private static ImmutableList<CommandButton> resolveCustomLayout(
      List<CommandButton> mediaButtonPreferences,
      List<CommandButton> customLayoutOriginal,
      Bundle sessionExtras,
      SessionCommands sessionCommands,
      Player.Commands playerCommands,
      int interfaceVersion) {
    if (!customLayoutOriginal.isEmpty()) {
      return CommandButton.copyWithUnavailableButtonsDisabled(
          customLayoutOriginal, sessionCommands, playerCommands);
    }
    boolean backSlotAllowed =
        !sessionExtras.getBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV)
            && !playerCommands.containsAny(
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS);
    boolean forwardSlotAllowed =
        !sessionExtras.getBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT)
            && !playerCommands.containsAny(
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT);
    return CommandButton.getCustomLayoutFromMediaButtonPreferences(
        mediaButtonPreferences, backSlotAllowed, forwardSlotAllowed, interfaceVersion);
  }

  @SuppressWarnings("deprecation") // Removing deprecated volume commands
  private Commands createIntersectedCommandsWithControllerOverrides(
      Commands commandFromSession, Commands commandsFromPlayer) {
    Commands intersectedCommands = MediaUtils.intersect(commandFromSession, commandsFromPlayer);
    // Release is always available as it just releases the connection, not the underlying player.
    // Device volume setting is not available for local playback.
    boolean removeDeviceVolumeCommands =
        playerInfo.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_LOCAL
            && !allowDeviceVolumeCommandsForLocalPlayback;
    if (intersectedCommands.contains(Player.COMMAND_RELEASE)
        && (!removeDeviceVolumeCommands
            || !intersectedCommands.containsAny(
                Player.COMMAND_SET_DEVICE_VOLUME,
                Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
                Player.COMMAND_ADJUST_DEVICE_VOLUME,
                Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS))) {
      return intersectedCommands;
    }
    return intersectedCommands
        .buildUpon()
        .add(Player.COMMAND_RELEASE)
        .removeIf(Player.COMMAND_SET_DEVICE_VOLUME, removeDeviceVolumeCommands)
        .removeIf(Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, removeDeviceVolumeCommands)
        .removeIf(Player.COMMAND_ADJUST_DEVICE_VOLUME, removeDeviceVolumeCommands)
        .removeIf(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS, removeDeviceVolumeCommands)
        .build();
  }

  // This will be called on the main thread.
  private class SessionServiceConnection implements ServiceConnection {

    private final Bundle connectionHints;

    public SessionServiceConnection(Bundle connectionHints) {
      this.connectionHints = connectionHints;
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder service) {
      boolean connectionRequested = false;
      try {
        // Note that it's always main-thread.
        if (!token.getPackageName().equals(name.getPackageName())) {
          Log.e(
              TAG,
              "Expected connection to "
                  + token.getPackageName()
                  + " but is"
                  + " connected to "
                  + name);
          return;
        }
        IMediaSessionService iService = IMediaSessionService.Stub.asInterface(service);
        if (iService == null) {
          Log.e(TAG, "Service interface is missing.");
          return;
        }
        ConnectionRequest request =
            new ConnectionRequest(
                getContext().getPackageName(),
                Process.myPid(),
                connectionHints,
                instance.getMaxCommandsForMediaItems());
        iService.connect(controllerStub, request.toBundle());
        connectionRequested = true;
      } catch (RemoteException e) {
        Log.w(TAG, "Service " + name + " has died prematurely");
      } finally {
        if (!connectionRequested) {
          getInstance().runOnApplicationLooper(getInstance()::release);
        }
      }
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
      // Temporal lose of the binding because of the service crash. System will automatically
      // rebind, but we'd better to release() here. Otherwise ControllerCallback#onConnected()
      // would be called multiple times, and the controller would be connected to the
      // different session everytime.
      getInstance().runOnApplicationLooper(getInstance()::release);
    }

    @Override
    public void onBindingDied(ComponentName name) {
      // Permanent lose of the binding because of the service package update or removed.
      // This SessionServiceRecord will be removed accordingly, but forget session binder here
      // for sure.
      getInstance().runOnApplicationLooper(getInstance()::release);
    }
  }

  private class SurfaceCallback
      implements SurfaceHolder.Callback, TextureView.SurfaceTextureListener {

    // SurfaceHolder.Callback implementation

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
      if (videoSurfaceHolder != holder) {
        return;
      }
      videoSurface = holder.getSurface();
      Rect surfaceSize = holder.getSurfaceFrame();
      setVideoSurfaceWithSize(videoSurface, surfaceSize.width(), surfaceSize.height());
      onSurfaceSizeChanged(surfaceSize.width(), surfaceSize.height());
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
      if (videoSurfaceHolder != holder || !isConnected()) {
        return;
      }
      if (getSessionInterfaceVersion() >= 8) {
        dispatchRemoteSessionTaskWithPlayerCommandAndWaitForFuture(
            (iSession, seq) -> iSession.onSurfaceSizeChanged(controllerStub, seq, width, height));
      }
      onSurfaceSizeChanged(width, height);
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
      if (videoSurfaceHolder != holder) {
        return;
      }
      videoSurface = null;
      setVideoSurfaceWithSize(/* surface= */ null, /* width= */ 0, /* height= */ 0);
      onSurfaceSizeChanged(/* width= */ 0, /* height= */ 0);
    }

    // TextureView.SurfaceTextureListener implementation

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture surfaceTexture, int width, int height) {
      if (videoTextureView == null || videoTextureView.getSurfaceTexture() != surfaceTexture) {
        return;
      }
      videoSurface = new Surface(surfaceTexture);
      setVideoSurfaceWithSize(videoSurface, width, height);
      onSurfaceSizeChanged(width, height);
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture surfaceTexture, int width, int height) {
      if (videoTextureView == null
          || videoTextureView.getSurfaceTexture() != surfaceTexture
          || !isConnected()) {
        return;
      }
      if (getSessionInterfaceVersion() >= 8) {
        dispatchRemoteSessionTaskWithPlayerCommandAndWaitForFuture(
            (iSession, seq) -> iSession.onSurfaceSizeChanged(controllerStub, seq, width, height));
      }
      onSurfaceSizeChanged(width, height);
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture surfaceTexture) {
      if (videoTextureView == null || videoTextureView.getSurfaceTexture() != surfaceTexture) {
        return true;
      }
      videoSurface = null;
      setVideoSurfaceWithSize(/* surface= */ null, /* width= */ 0, /* height= */ 0);
      onSurfaceSizeChanged(/* width= */ 0, /* height= */ 0);
      return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture surface) {
      // Do nothing.
    }
  }

  private class FlushCommandQueueHandler {

    private static final int MSG_FLUSH_COMMAND_QUEUE = 1;

    private final Handler handler;

    public FlushCommandQueueHandler(Looper looper) {
      handler = new Handler(looper, /* callback= */ this::handleMessage);
    }

    public void sendFlushCommandQueueMessage() {
      if (iSession != null && !handler.hasMessages(MSG_FLUSH_COMMAND_QUEUE)) {
        // Send message to notify the end of the transaction. It will be handled when the current
        // looper iteration is over.
        handler.sendEmptyMessage(MSG_FLUSH_COMMAND_QUEUE);
      }
    }

    public void release() {
      if (handler.hasMessages(MSG_FLUSH_COMMAND_QUEUE)) {
        flushCommandQueue();
      }
      handler.removeCallbacksAndMessages(/* token= */ null);
    }

    private boolean handleMessage(Message msg) {
      if (msg.what == MSG_FLUSH_COMMAND_QUEUE) {
        flushCommandQueue();
      }
      return true;
    }

    private void flushCommandQueue() {
      if (iSession != null && iSession.asBinder().isBinderAlive()) {
        try {
          iSession.flushCommandQueue(controllerStub);
        } catch (RemoteException e) {
          Log.w(TAG, "Error in sending flushCommandQueue", e);
        }
      }
    }
  }

  private static final class PeriodInfo {
    private final int index;
    private final long periodPositionUs;

    public PeriodInfo(int index, long periodPositionUs) {
      this.index = index;
      this.periodPositionUs = periodPositionUs;
    }
  }
}
