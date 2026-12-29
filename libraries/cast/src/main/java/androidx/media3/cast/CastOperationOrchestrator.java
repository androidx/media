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
package androidx.media3.cast;

import static java.lang.annotation.ElementType.TYPE_USE;

import androidx.annotation.IntDef;
import androidx.media3.cast.CastTimeline.ItemUid;
import androidx.media3.common.C;
import androidx.media3.common.Player;
import androidx.media3.common.PlayerTransferState;
import androidx.media3.common.util.Log;
import com.google.android.gms.cast.CastStatusCodes;
import com.google.android.gms.cast.MediaQueueItem;
import com.google.android.gms.cast.MediaStatus;
import com.google.android.gms.cast.framework.media.RemoteMediaClient;
import com.google.android.gms.cast.framework.media.RemoteMediaClient.MediaChannelResult;
import com.google.android.gms.common.api.Status;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * Coordinates Cast timeline and playback-state mutations and computes optimistic masked {@link
 * CastPlayerStateSnapshot CastPlayerStateSnapshots} on top of the receiver state as reported by the
 * Cast SDK.
 *
 * <p>Pending operations are held in a single FIFO queue with at most one operation in flight at a
 * time, while optimistic masking keeps the exposed {@link CastPlayerStateSnapshot} updated
 * synchronously.
 */
/* package */ final class CastOperationOrchestrator {

  /** Listener for changes to the exposed {@link CastPlayerStateSnapshot}. */
  public interface StateChangeListener {
    /**
     * Called when the current {@link CastPlayerStateSnapshot} changes.
     *
     * @param snapshot The new {@link CastPlayerStateSnapshot}.
     * @param reason The {@link StateChangeReason} of the snapshot change.
     */
    void onStateSnapshotChanged(CastPlayerStateSnapshot snapshot, @StateChangeReason int reason);
  }

  /**
   * The reason for a {@link CastPlayerStateSnapshot} change. One of {@link
   * #STATE_CHANGE_REASON_APP_OPERATION}, {@link #STATE_CHANGE_REASON_RECEIVER_UPDATE}, or {@link
   * #STATE_CHANGE_REASON_RESET}.
   */
  @Documented
  @Retention(RetentionPolicy.SOURCE)
  @Target(TYPE_USE)
  @IntDef({
    STATE_CHANGE_REASON_APP_OPERATION,
    STATE_CHANGE_REASON_RECEIVER_UPDATE,
    STATE_CHANGE_REASON_RESET
  })
  public @interface StateChangeReason {}

  /**
   * The change originated from an operation on {@link RemoteCastPlayer} enqueued via {@link
   * #enqueue}.
   */
  public static final int STATE_CHANGE_REASON_APP_OPERATION = 1;

  /**
   * The change originated from a Cast receiver state update or an operation failure rollback to
   * receiver state.
   */
  public static final int STATE_CHANGE_REASON_RECEIVER_UPDATE = 2;

  /** The change originated from {@link #reset} and should not trigger player listener callbacks. */
  public static final int STATE_CHANGE_REASON_RESET = 3;

  private static final String TAG = "CastOpOrchestrator";

  /**
   * Used to fetch the current {@link PlayerTransferState} when executing a {@link QueuedOperation}.
   */
  private final Supplier<PlayerTransferState> playerTransferStateSupplier;

  private final CastTimelineTracker timelineTracker;
  private final StateChangeListener onStateChangedListener;
  private final ArrayDeque<QueuedOperation> queuedOperations;
  private @Nullable QueuedOperation activeOperation;
  private @Nullable PlayerTransferState activeLoadTransferState;
  private boolean wasQueueEnded;
  private boolean isReloadingFromQueueEnd;

  /**
   * The {@link CastPlayerStateSnapshot} that represents the receiver state as reported by the Cast
   * SDK.
   */
  private CastPlayerStateSnapshot baseSnapshot;

  /**
   * The {@link CastPlayerStateSnapshot} obtained after applying the masking from all queued
   * operations to {@link #baseSnapshot}.
   */
  private CastPlayerStateSnapshot maskedSnapshot;

  public CastOperationOrchestrator(
      Supplier<PlayerTransferState> playerTransferStateSupplier,
      MediaItemConverter mediaItemConverter,
      StateChangeListener onStateChangedListener) {
    this.playerTransferStateSupplier = playerTransferStateSupplier;
    this.timelineTracker = new CastTimelineTracker(mediaItemConverter);
    this.onStateChangedListener = onStateChangedListener;
    this.queuedOperations = new ArrayDeque<>();
    this.baseSnapshot = CastPlayerStateSnapshot.EMPTY;
    this.maskedSnapshot = CastPlayerStateSnapshot.EMPTY;
  }

  /** Returns the {@link ItemUid} for the given receiver item ID. */
  public @Nullable ItemUid getItemUid(int receiverItemId) {
    return timelineTracker.getItemUid(receiverItemId);
  }

  /** Returns whether a queue reload operation from the ended state is currently in flight. */
  public boolean isReloadingFromQueueEnd() {
    return isReloadingFromQueueEnd;
  }

  /**
   * Clears all pending and active operations and resets the orchestrator state.
   *
   * @param clearSnapshots {@code true} to clear the timeline, window index, and masked position to
   *     empty defaults while preserving playback-state fields such as {@code playWhenReady} and
   *     {@code repeatMode} (for example, when connecting to a new Cast session so media from a
   *     previous session is not carried over, while subsequent receiver updates still diff against
   *     the prior player state), or {@code false} to retain the last known {@link
   *     CastPlayerStateSnapshot} (for example, when a Cast session ends and the player preserves
   *     its final timeline and playback state).
   */
  public void reset(boolean clearSnapshots) {
    clearPendingOperations();
    wasQueueEnded = false;
    if (clearSnapshots) {
      baseSnapshot =
          CastPlayerStateSnapshot.EMPTY
              .buildUpon()
              .setPlayWhenReady(maskedSnapshot.playWhenReady)
              .setRepeatMode(maskedSnapshot.repeatMode)
              .build();
      maskedSnapshot = baseSnapshot;
    } else {
      baseSnapshot = maskedSnapshot;
    }
    timelineTracker.reset();
    onStateChangedListener.onStateSnapshotChanged(maskedSnapshot, STATE_CHANGE_REASON_RESET);
  }

  /**
   * Enqueues a {@link QueuedOperation}, updates the masked {@link CastPlayerStateSnapshot}, and
   * dispatches the next eligible operation to {@code remoteMediaClient} if none is currently
   * active.
   */
  public void enqueue(QueuedOperation operation, RemoteMediaClient remoteMediaClient) {
    CastPlayerStateSnapshot previousSnapshot = maskedSnapshot;
    if (operation.replacesPreviousOperations()) {
      clearPendingOperations();
      timelineTracker.reset();
    } else if (operation.isPlaybackStateOperation()) {
      // Coalesce un-dispatched trailing playback-state operations of the same type without crossing
      // any timeline operation or removing the in-flight activeOperation.
      for (Iterator<QueuedOperation> iterator = queuedOperations.descendingIterator();
          iterator.hasNext(); ) {
        QueuedOperation queued = iterator.next();
        if (!queued.isPlaybackStateOperation()) {
          break;
        }
        if (queued != activeOperation && queued.getClass() == operation.getClass()) {
          iterator.remove();
        }
      }
    }
    queuedOperations.addLast(operation);
    maskedSnapshot = operation.createMaskedSnapshot(maskedSnapshot, timelineTracker);
    dispatchNextOperationIfPossible(
        remoteMediaClient, readReceiverPlaybackState(remoteMediaClient));
    if (!maskedSnapshot.equals(previousSnapshot)) {
      onStateChangedListener.onStateSnapshotChanged(
          maskedSnapshot, STATE_CHANGE_REASON_APP_OPERATION);
    }
  }

  /**
   * Updates the receiver {@link #baseSnapshot} from {@code remoteMediaClient}, recomputes {@link
   * #maskedSnapshot}, dispatches any unblocked queued operations, and notifies the state change
   * listener if {@link #maskedSnapshot} has changed.
   *
   * <p>This method should be called when the receiver queue or playback state changes. For example,
   * upon {@code onStatusUpdated()} or {@code mediaQueueChanged()}.
   */
  public void onReceiverStateUpdated(@Nullable RemoteMediaClient remoteMediaClient) {
    CastPlayerStateSnapshot previousSnapshot = maskedSnapshot;
    ReceiverPlaybackState receiverState = readReceiverPlaybackState(remoteMediaClient);
    // When the receiver finishes playing the last item in the queue, it ends its media session and
    // clears its MediaQueue. Retain the existing base timeline positioned at the last window
    // instead of fetching an empty timeline from the receiver, so the player stays in STATE_ENDED
    // with its queue intact for subsequent seeks or queue modifications.
    if (receiverState.hasQueueEnded) {
      if (!wasQueueEnded && !isReloadingFromQueueEnd) {
        timelineTracker.updateStateOnQueueEnd();
        int lastWindowIndex = Math.max(0, baseSnapshot.timeline.getWindowCount() - 1);
        baseSnapshot =
            baseSnapshot
                .buildUpon()
                .setCurrentWindowIndex(lastWindowIndex)
                .setMaskedPositionMs(C.TIME_UNSET)
                .build();
      }
      wasQueueEnded = true;
    } else {
      wasQueueEnded = false;
      isReloadingFromQueueEnd = false;
      CastTimeline receiverTimeline =
          remoteMediaClient != null && remoteMediaClient.getMediaStatus() != null
              ? timelineTracker.getCastTimeline(remoteMediaClient)
              : CastTimeline.EMPTY_CAST_TIMELINE;
      int receiverWindowIndex =
          remoteMediaClient != null
              ? fetchReceiverWindowIndex(remoteMediaClient, timelineTracker, receiverTimeline)
              : 0;
      boolean isReceiverTimelineComplete = !timelineTracker.hasPendingQueueFetches();
      boolean isLoading =
          remoteMediaClient != null
              && remoteMediaClient.getPlayerState() == MediaStatus.PLAYER_STATE_LOADING;
      // Avoid overwriting a populated timeline with incomplete MediaQueue fetches (which contain
      // empty/placeholder items), except to bootstrap an initially empty timeline on session join.
      boolean updateBaseTimeline =
          isReceiverTimelineComplete
              || (!isTimelineOperationPending() && maskedSnapshot.timeline.isEmpty());
      // Hold maskedPositionMs through PLAYER_STATE_LOADING because getApproximateStreamPosition()
      // still reports the previous item's position until loading ends (or another item takes over).
      // Custom MediaItemConverters that leave MediaInfo.customData null do not receive a synthetic
      // UID, so receiverTimeline assigns a fresh ItemUid and unmasks on the first complete update.
      boolean playingItemChanged =
          updateBaseTimeline
              && (receiverTimeline.isEmpty()
                  || !Objects.equals(
                      getCurrentPeriodUid(baseSnapshot.timeline, baseSnapshot.currentWindowIndex),
                      getCurrentPeriodUid(receiverTimeline, receiverWindowIndex)));
      boolean clearMaskedPosition =
          baseSnapshot.maskedPositionMs != C.TIME_UNSET && (!isLoading || playingItemChanged);
      // Ignore old-session playback state during an in-flight load, and ignore null values when no
      // media session is active or the receiver is in PLAYER_STATE_LOADING (where isPaused() and
      // default MediaStatus fields are unreliable).
      @Nullable Boolean receiverPlayWhenReady =
          activeLoadTransferState == null ? receiverState.playWhenReady : null;
      @Player.RepeatMode
      @Nullable Integer receiverRepeatMode =
          activeLoadTransferState == null ? receiverState.repeatMode : null;
      if (updateBaseTimeline
          || clearMaskedPosition
          || receiverPlayWhenReady != null
          || receiverRepeatMode != null) {
        CastPlayerStateSnapshot.Builder baseBuilder = baseSnapshot.buildUpon();
        if (updateBaseTimeline) {
          baseBuilder.setTimeline(receiverTimeline).setCurrentWindowIndex(receiverWindowIndex);
        }
        if (clearMaskedPosition) {
          baseBuilder.setMaskedPositionMs(C.TIME_UNSET);
        }
        if (receiverPlayWhenReady != null) {
          baseBuilder.setPlayWhenReady(receiverPlayWhenReady);
        }
        if (receiverRepeatMode != null) {
          baseBuilder.setRepeatMode(receiverRepeatMode);
        }
        baseSnapshot = baseBuilder.build();
      }
    }
    recomputeMaskedSnapshot();
    if (remoteMediaClient != null) {
      dispatchNextOperationIfPossible(remoteMediaClient, receiverState);
    }
    if (!maskedSnapshot.equals(previousSnapshot)) {
      onStateChangedListener.onStateSnapshotChanged(
          maskedSnapshot, STATE_CHANGE_REASON_RECEIVER_UPDATE);
    }
  }

  private void dispatchNextOperationIfPossible(
      RemoteMediaClient remoteMediaClient, ReceiverPlaybackState receiverState) {
    if (queuedOperations.isEmpty()) {
      return;
    }
    boolean modifiedBaseOrQueue = false;
    @Nullable QueuedOperation currentActiveOperation = activeOperation;
    if (currentActiveOperation != null) {
      // If a playback-state operation is in flight when the media session ends (or disappears),
      // commit it locally so its target value carries into the next load() instead of being
      // reverted by an eventual receiver error callback.
      if (currentActiveOperation.isPlaybackStateOperation() && !receiverState.hasActiveMedia) {
        activeOperation = null;
        queuedOperations.removeFirstOccurrence(currentActiveOperation);
        baseSnapshot = currentActiveOperation.createMaskedSnapshot(baseSnapshot, timelineTracker);
        modifiedBaseOrQueue = true;
      } else {
        return;
      }
    }

    @Nullable QueuedOperation opToDispatch = null;
    @Nullable CastPlayerStateSnapshot reloadTargetSnapshot = null;
    while (!queuedOperations.isEmpty()) {
      QueuedOperation head = queuedOperations.peekFirst();
      if (head.isPlaybackStateOperation()) {
        if (!receiverState.hasActiveMedia) {
          // No active media session: commit locally so the target value carries into the next
          // load().
          queuedOperations.removeFirst();
          baseSnapshot = head.createMaskedSnapshot(baseSnapshot, timelineTracker);
          modifiedBaseOrQueue = true;
          continue;
        }
        opToDispatch = head;
        break;
      }
      // Wait for pending MediaQueue item fetches to complete before dispatching operations that
      // depend on receiver item IDs, so timelineTracker has mapped all synthetic UIDs from the
      // preceding operation to their receiver item IDs.
      if (head.requiresCompleteTimeline() && timelineTracker.hasPendingQueueFetches()) {
        break;
      }
      if (receiverState.hasQueueEnded) {
        if (isReloadingFromQueueEnd) {
          break;
        }
        CastPlayerStateSnapshot targetSnapshot =
            head.createMaskedSnapshot(baseSnapshot, timelineTracker);
        // If the operation clears the retained timeline or only mutates an already-ended playlist
        // without initiating playback, complete it locally without calling the receiver so the
        // player stays in STATE_ENDED (or transitions to STATE_IDLE if the timeline becomes empty).
        if (targetSnapshot.timeline.isEmpty() || !head.shouldReloadOnQueueEnd(baseSnapshot)) {
          queuedOperations.removeFirst();
          baseSnapshot = targetSnapshot.buildUpon().setMaskedPositionMs(C.TIME_UNSET).build();
          modifiedBaseOrQueue = true;
          continue;
        }
        opToDispatch = head;
        reloadTargetSnapshot = targetSnapshot;
        break;
      }
      // When no local operation is in flight and the receiver timeline is ready for this operation,
      // if it still cannot execute (for example, because another sender removed its target item or
      // MediaStatus is unavailable), drop it to avoid permanently blocking subsequent operations.
      if (!head.canExecute(timelineTracker, remoteMediaClient)) {
        queuedOperations.removeFirst();
        modifiedBaseOrQueue = true;
        Log.w(
            TAG,
            "Dropping queued operation because it cannot execute on the receiver: "
                + head.getName());
        continue;
      }
      opToDispatch = head;
      break;
    }

    if (modifiedBaseOrQueue) {
      recomputeMaskedSnapshot();
    }
    if (opToDispatch == null) {
      return;
    }

    // Reserve activeOperation before invoking execute() so a synchronous result callback cannot
    // re-entrantly dispatch the same operation twice.
    QueuedOperation operation = opToDispatch;
    CastPlayerStateSnapshot executionState =
        operation.replacesPreviousOperations() ? maskedSnapshot : baseSnapshot;
    PlayerTransferState transferState = buildPlayerTransferState(executionState);
    activeOperation = operation;
    if (reloadTargetSnapshot != null) {
      activeLoadTransferState = transferState;
      isReloadingFromQueueEnd = true;
      MediaQueueItem[] itemsToLoad =
          timelineTracker.toMediaQueueItems(reloadTargetSnapshot.timeline);
      QueuedOperation.executeLoad(
              remoteMediaClient,
              itemsToLoad,
              transferState,
              reloadTargetSnapshot.currentWindowIndex,
              operation.getReloadStartPositionMs())
          .setResultCallback(mediaChannelResult ->
              onOperationResult(operation, mediaChannelResult, remoteMediaClient));
    } else {
      if (operation.executesLoad(remoteMediaClient)) {
        activeLoadTransferState = transferState;
      }
      operation
          .execute(remoteMediaClient, timelineTracker, transferState)
          .setResultCallback(mediaChannelResult ->
              onOperationResult(operation, mediaChannelResult, remoteMediaClient));
    }
  }

  private void onOperationResult(
      QueuedOperation operation,
      MediaChannelResult mediaChannelResult,
      RemoteMediaClient remoteMediaClient) {
    // Reference check: if an operation that replaces previous operations (such as
    // SetMediaItemsOperation) or reset() cleared or replaced activeOperation while this operation
    // was in flight, ignore the stale callback.
    if (operation != activeOperation) {
      return;
    }
    @Nullable PlayerTransferState loadTransferState = activeLoadTransferState;
    activeOperation = null;
    activeLoadTransferState = null;
    @Nullable Status status = mediaChannelResult != null ? mediaChannelResult.getStatus() : null;
    if (operation.isPlaybackStateOperation()) {
      queuedOperations.removeFirstOccurrence(operation);
      if (status != null && status.isSuccess()) {
        // Commit succeeded playback-state operations onto baseSnapshot so that while the receiver
        // is still in PLAYER_STATE_LOADING (where receiver-reported playback state is unavailable),
        // recomputeMaskedSnapshot() preserves the completed operation instead of reverting.
        baseSnapshot = operation.createMaskedSnapshot(baseSnapshot, timelineTracker);
      } else {
        CastUtils.logOperationFailedIfStatusError(TAG, operation.getName(), mediaChannelResult);
      }
      onReceiverStateUpdated(remoteMediaClient);
      return;
    }
    boolean isReplaced = status != null && status.getStatusCode() == CastStatusCodes.REPLACED;
    boolean isError = status != null && !status.isSuccess() && !isReplaced;
    if (isError) {
      CastUtils.logOperationFailedIfStatusError(TAG, operation.getName(), mediaChannelResult);
      clearPendingOperations();
      ReceiverPlaybackState receiverState = readReceiverPlaybackState(remoteMediaClient);
      CastPlayerStateSnapshot.Builder baseBuilder = baseSnapshot.buildUpon();
      boolean baseUpdated = false;
      if (receiverState.playWhenReady != null) {
        baseBuilder.setPlayWhenReady(receiverState.playWhenReady);
        baseUpdated = true;
      }
      if (receiverState.repeatMode != null) {
        baseBuilder.setRepeatMode(receiverState.repeatMode);
        baseUpdated = true;
      }
      if (baseSnapshot.maskedPositionMs != C.TIME_UNSET
          && remoteMediaClient.getPlayerState() != MediaStatus.PLAYER_STATE_LOADING) {
        baseBuilder.setMaskedPositionMs(C.TIME_UNSET);
        baseUpdated = true;
      }
      if (baseUpdated) {
        baseSnapshot = baseBuilder.build();
      }
      maskedSnapshot = baseSnapshot;
      onStateChangedListener.onStateSnapshotChanged(
          maskedSnapshot, STATE_CHANGE_REASON_RECEIVER_UPDATE);
      return;
    }
    if (isReplaced && loadTransferState != null) {
      clearPendingOperations();
      onReceiverStateUpdated(remoteMediaClient);
      return;
    }
    if (!isReplaced) {
      // Commit this completed operation onto baseSnapshot so that if receiver MediaQueue fetches
      // are still pending (hasPendingQueueFetches() == true) or the receiver is still in
      // PLAYER_STATE_LOADING, subsequent recomputations of maskedSnapshot preserve the completed
      // operation's timeline/window until the receiver reports its final state. Unmask position
      // immediately unless the receiver is still in PLAYER_STATE_LOADING (where
      // getApproximateStreamPosition() has not yet caught up to the load/seek target).
      CastPlayerStateSnapshot committed =
          operation.createMaskedSnapshot(baseSnapshot, timelineTracker);
      if (remoteMediaClient.getPlayerState() != MediaStatus.PLAYER_STATE_LOADING) {
        committed = committed.buildUpon().setMaskedPositionMs(C.TIME_UNSET).build();
      }
      if (loadTransferState != null) {
        committed = applyLoadTransferState(committed, loadTransferState);
      }
      baseSnapshot = committed;
    }
    queuedOperations.removeFirstOccurrence(operation);
    onReceiverStateUpdated(remoteMediaClient);
  }

  private void clearPendingOperations() {
    queuedOperations.clear();
    activeOperation = null;
    activeLoadTransferState = null;
    isReloadingFromQueueEnd = false;
  }

  private boolean isTimelineOperationPending() {
    for (QueuedOperation operation : queuedOperations) {
      if (!operation.isPlaybackStateOperation()) {
        return true;
      }
    }
    return false;
  }

  private PlayerTransferState buildPlayerTransferState(CastPlayerStateSnapshot snapshot) {
    return playerTransferStateSupplier
        .get()
        .buildUpon()
        .setPlayWhenReady(snapshot.playWhenReady)
        .setRepeatMode(snapshot.repeatMode)
        .build();
  }

  private void recomputeMaskedSnapshot() {
    CastPlayerStateSnapshot current =
        activeLoadTransferState != null
            ? applyLoadTransferState(baseSnapshot, activeLoadTransferState)
            : baseSnapshot;
    for (QueuedOperation operation : queuedOperations) {
      current = operation.createMaskedSnapshot(current, timelineTracker);
    }
    maskedSnapshot = current;
  }

  private static CastPlayerStateSnapshot applyLoadTransferState(
      CastPlayerStateSnapshot snapshot, PlayerTransferState loadTransferState) {
    return snapshot
        .buildUpon()
        .setPlayWhenReady(loadTransferState.getPlayWhenReady())
        .setRepeatMode(loadTransferState.getRepeatMode())
        .build();
  }

  private static ReceiverPlaybackState readReceiverPlaybackState(
      @Nullable RemoteMediaClient remoteMediaClient) {
    if (remoteMediaClient == null) {
      return new ReceiverPlaybackState(
          /* hasActiveMedia= */ false,
          /* hasQueueEnded= */ false,
          /* playWhenReady= */ null,
          /* repeatMode= */ null);
    }
    boolean hasQueueEnded = CastUtils.hasQueueEnded(remoteMediaClient);
    @Nullable MediaStatus mediaStatus = remoteMediaClient.getMediaStatus();
    boolean hasActiveMedia = !hasQueueEnded && mediaStatus != null;
    @Nullable Boolean playWhenReady = null;
    @Player.RepeatMode
    @Nullable Integer repeatMode = null;
    if (!hasQueueEnded
        && mediaStatus != null
        && remoteMediaClient.getPlayerState() != MediaStatus.PLAYER_STATE_LOADING) {
      playWhenReady = !remoteMediaClient.isPaused();
      repeatMode = fetchReceiverRepeatMode(mediaStatus);
    }
    return new ReceiverPlaybackState(hasActiveMedia, hasQueueEnded, playWhenReady, repeatMode);
  }

  private static @Player.RepeatMode int fetchReceiverRepeatMode(MediaStatus mediaStatus) {
    int queueRepeatMode = mediaStatus.getQueueRepeatMode();
    switch (queueRepeatMode) {
      case MediaStatus.REPEAT_MODE_REPEAT_SINGLE:
        return Player.REPEAT_MODE_ONE;
      case MediaStatus.REPEAT_MODE_REPEAT_ALL:
      case MediaStatus.REPEAT_MODE_REPEAT_ALL_AND_SHUFFLE:
        return Player.REPEAT_MODE_ALL;
      case MediaStatus.REPEAT_MODE_REPEAT_OFF:
        return Player.REPEAT_MODE_OFF;
      default:
        throw new IllegalStateException("Unexpected Cast queue repeat mode: " + queueRepeatMode);
    }
  }

  private static int fetchReceiverWindowIndex(
      RemoteMediaClient remoteMediaClient,
      CastTimelineTracker timelineTracker,
      CastTimeline timeline) {
    int itemId = CastUtils.getCurrentOrLoadingItemId(remoteMediaClient);
    int windowIndex = C.INDEX_UNSET;
    if (itemId != MediaQueueItem.INVALID_ITEM_ID) {
      ItemUid itemUid = timelineTracker.getItemUid(itemId);
      if (itemUid != null) {
        windowIndex = timeline.getIndexOfPeriod(itemUid);
      }
    }
    if (windowIndex == C.INDEX_UNSET) {
      windowIndex = 0;
    }
    return windowIndex;
  }

  private static @Nullable Object getCurrentPeriodUid(CastTimeline timeline, int windowIndex) {
    return !timeline.isEmpty() && windowIndex >= 0 && windowIndex < timeline.getWindowCount()
        ? timeline.getUidOfPeriod(windowIndex)
        : null;
  }

  /** Snapshot of the receiver's non-timeline playback state read from {@link RemoteMediaClient}. */
  private static final class ReceiverPlaybackState {
    public final boolean hasActiveMedia;
    public final boolean hasQueueEnded;

    /**
     * Receiver-reported {@code playWhenReady}, or {@code null} when unavailable or unreliable (for
     * example, when there is no active media session or while the receiver is in {@link
     * MediaStatus#PLAYER_STATE_LOADING}).
     */
    public final @Nullable Boolean playWhenReady;

    /**
     * Receiver-reported {@link Player.RepeatMode}, or {@code null} when unavailable or unreliable
     * (for example, when there is no active media session or while the receiver is in {@link
     * MediaStatus#PLAYER_STATE_LOADING}).
     */
    public final @Player.RepeatMode @Nullable Integer repeatMode;

    private ReceiverPlaybackState(
        boolean hasActiveMedia,
        boolean hasQueueEnded,
        @Nullable Boolean playWhenReady,
        @Player.RepeatMode @Nullable Integer repeatMode) {
      this.hasActiveMedia = hasActiveMedia;
      this.hasQueueEnded = hasQueueEnded;
      this.playWhenReady = playWhenReady;
      this.repeatMode = repeatMode;
    }
  }
}
