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

import androidx.media3.cast.CastTimeline.ItemUid;
import androidx.media3.common.C;
import androidx.media3.common.Player;
import androidx.media3.common.Player.TimelineChangeReason;
import androidx.media3.common.PlayerTransferState;
import androidx.media3.common.util.Log;
import com.google.android.gms.cast.CastStatusCodes;
import com.google.android.gms.cast.MediaQueueItem;
import com.google.android.gms.cast.MediaStatus;
import com.google.android.gms.cast.framework.media.RemoteMediaClient;
import com.google.android.gms.cast.framework.media.RemoteMediaClient.MediaChannelResult;
import com.google.android.gms.common.api.Status;
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * Coordinates Cast playback operations and computes optimistic masked {@link
 * CastPlayerStateSnapshot CastPlayerStateSnapshots} on top of the receiver state as reported by the
 * Cast SDK.
 */
/* package */ final class CastOperationOrchestrator {

  /** Listener for changes to the exposed {@link CastPlayerStateSnapshot}. */
  public interface StateChangeListener {
    /**
     * Called when the current {@link CastPlayerStateSnapshot} changes.
     *
     * @param snapshot The new {@link CastPlayerStateSnapshot}.
     * @param timelineChangeReason The {@link TimelineChangeReason} if listeners should be notified
     *     of the change, or {@code null} when resetting the snapshot as a result of {@link #reset}
     *     or if the timeline doesn't change.
     */
    void onStateSnapshotChanged(
        CastPlayerStateSnapshot snapshot,
        @TimelineChangeReason @Nullable Integer timelineChangeReason);
  }

  private static final String TAG = "CastOpOrchestrator";

  /**
   * Used to fetch the current {@link PlayerTransferState} when executing a {@link QueuedOperation}.
   */
  private final Supplier<PlayerTransferState> playerTransferStateSupplier;

  private final CastTimelineTracker timelineTracker;
  private final StateChangeListener onStateChangedListener;
  private final ArrayDeque<QueuedOperation> queuedOperations;
  private @Nullable QueuedOperation activeOperation;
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
   * @param clearSnapshots {@code true} to reset the current {@link CastPlayerStateSnapshot} to
   *     {@link CastPlayerStateSnapshot#EMPTY} (for example, when connecting to a new Cast session
   *     so state from a previous session is not carried over), or {@code false} to retain the last
   *     known {@link CastPlayerStateSnapshot} (for example, when a Cast session ends and the player
   *     preserves its final timeline and playback state).
   */
  public void reset(boolean clearSnapshots) {
    queuedOperations.clear();
    activeOperation = null;
    wasQueueEnded = false;
    isReloadingFromQueueEnd = false;
    if (clearSnapshots) {
      baseSnapshot = CastPlayerStateSnapshot.EMPTY;
      maskedSnapshot = CastPlayerStateSnapshot.EMPTY;
    } else {
      baseSnapshot = maskedSnapshot;
    }
    timelineTracker.reset();
    onStateChangedListener.onStateSnapshotChanged(maskedSnapshot, /* timelineChangeReason= */ null);
  }

  /**
   * Enqueues a {@link QueuedOperation}, updates the masked {@link CastPlayerStateSnapshot}, and
   * dispatches the next eligible operation to {@code remoteMediaClient} if none is currently
   * active.
   */
  public void enqueue(QueuedOperation operation, RemoteMediaClient remoteMediaClient) {
    CastPlayerStateSnapshot previousSnapshot = maskedSnapshot;
    if (operation.replacesPreviousOperations()) {
      queuedOperations.clear();
      activeOperation = null;
      isReloadingFromQueueEnd = false;
      timelineTracker.reset();
    }
    queuedOperations.addLast(operation);
    maskedSnapshot = operation.createMaskedSnapshot(maskedSnapshot, timelineTracker);
    dispatchNextOperationIfPossible(remoteMediaClient);
    if (!maskedSnapshot.equals(previousSnapshot)) {
      onStateChangedListener.onStateSnapshotChanged(
          maskedSnapshot, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    }
  }

  /**
   * Updates the receiver {@link #baseSnapshot} from {@code remoteMediaClient}, recomputes {@link
   * #maskedSnapshot}, dispatches any unblocked queued operations, and notifies the state change
   * listener if {@link #maskedSnapshot} has changed.
   *
   * <p>This method should be called when the receiver state changes. For example, upon {@code
   * onStatusUpdated()} or {@code mediaQueueChanged()}.
   */
  public void onReceiverStateUpdated(@Nullable RemoteMediaClient remoteMediaClient) {
    CastPlayerStateSnapshot previousSnapshot = maskedSnapshot;
    boolean hasQueueEnded = remoteMediaClient != null && CastUtils.hasQueueEnded(remoteMediaClient);
    // When the receiver finishes playing the last item in the queue, it ends its media session and
    // clears its MediaQueue. Retain the existing base timeline positioned at the last window
    // instead of fetching an empty timeline from the receiver, so the player stays in STATE_ENDED
    // with its queue intact for subsequent seeks or queue modifications.
    if (hasQueueEnded) {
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
      recomputeMaskedSnapshot();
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
              || (queuedOperations.isEmpty() && maskedSnapshot.timeline.isEmpty());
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
      if (updateBaseTimeline || clearMaskedPosition) {
        CastPlayerStateSnapshot.Builder baseBuilder = baseSnapshot.buildUpon();
        if (updateBaseTimeline) {
          baseBuilder.setTimeline(receiverTimeline).setCurrentWindowIndex(receiverWindowIndex);
        }
        if (clearMaskedPosition) {
          baseBuilder.setMaskedPositionMs(C.TIME_UNSET);
        }
        baseSnapshot = baseBuilder.build();
      }
      recomputeMaskedSnapshot();
    }
    if (remoteMediaClient != null) {
      dispatchNextOperationIfPossible(remoteMediaClient);
    }
    if (!maskedSnapshot.equals(previousSnapshot)) {
      onStateChangedListener.onStateSnapshotChanged(
          maskedSnapshot, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
    }
  }

  private void dispatchNextOperationIfPossible(RemoteMediaClient remoteMediaClient) {
    if (activeOperation != null || queuedOperations.isEmpty()) {
      return;
    }
    boolean modifiedBaseOrQueue = false;
    @Nullable QueuedOperation opToDispatch = null;
    @Nullable CastPlayerStateSnapshot reloadTargetSnapshot = null;
    while (!queuedOperations.isEmpty()) {
      QueuedOperation head = queuedOperations.peekFirst();
      // Wait for pending MediaQueue item fetches to complete before dispatching operations that
      // depend on receiver item IDs, so timelineTracker has mapped all synthetic UIDs from the
      // preceding operation to their receiver item IDs.
      if (head.requiresCompleteTimeline() && timelineTracker.hasPendingQueueFetches()) {
        break;
      }
      if (CastUtils.hasQueueEnded(remoteMediaClient)) {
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
        // Otherwise, reload the target timeline onto the receiver to start or resume playback.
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
    QueuedOperation operation = opToDispatch;
    activeOperation = operation;
    if (reloadTargetSnapshot != null) {
      isReloadingFromQueueEnd = true;
      MediaQueueItem[] itemsToLoad =
          timelineTracker.toMediaQueueItems(reloadTargetSnapshot.timeline);
      QueuedOperation.executeLoad(
              remoteMediaClient,
              itemsToLoad,
              playerTransferStateSupplier.get(),
              reloadTargetSnapshot.currentWindowIndex,
              operation.getReloadStartPositionMs())
          .setResultCallback(mediaChannelResult ->
              onOperationResult(operation, mediaChannelResult, remoteMediaClient));
      return;
    }
    operation
        .execute(remoteMediaClient, timelineTracker, playerTransferStateSupplier.get())
        .setResultCallback(mediaChannelResult ->
            onOperationResult(operation, mediaChannelResult, remoteMediaClient));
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
    activeOperation = null;
    @Nullable Status status = mediaChannelResult != null ? mediaChannelResult.getStatus() : null;
    boolean isReplaced = status != null && status.getStatusCode() == CastStatusCodes.REPLACED;
    boolean isError = status != null && !status.isSuccess() && !isReplaced;
    if (isError) {
      isReloadingFromQueueEnd = false;
      CastUtils.logOperationFailedIfStatusError(TAG, operation.getName(), mediaChannelResult);
      queuedOperations.clear();
      if (baseSnapshot.maskedPositionMs != C.TIME_UNSET
          && remoteMediaClient.getPlayerState() != MediaStatus.PLAYER_STATE_LOADING) {
        baseSnapshot = baseSnapshot.buildUpon().setMaskedPositionMs(C.TIME_UNSET).build();
      }
      maskedSnapshot = baseSnapshot;
      onStateChangedListener.onStateSnapshotChanged(
          maskedSnapshot, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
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
      baseSnapshot = committed;
    }
    if (queuedOperations.peekFirst() == operation) {
      queuedOperations.removeFirst();
    }
    onReceiverStateUpdated(remoteMediaClient);
  }

  private void recomputeMaskedSnapshot() {
    CastPlayerStateSnapshot current = baseSnapshot;
    for (QueuedOperation operation : queuedOperations) {
      current = operation.createMaskedSnapshot(current, timelineTracker);
    }
    maskedSnapshot = current;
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
}
