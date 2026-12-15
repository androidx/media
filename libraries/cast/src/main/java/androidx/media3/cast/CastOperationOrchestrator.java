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
import com.google.android.gms.cast.framework.media.RemoteMediaClient;
import com.google.android.gms.cast.framework.media.RemoteMediaClient.MediaChannelResult;
import com.google.android.gms.common.api.Status;
import java.util.ArrayDeque;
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
      if (isReceiverTimelineComplete
          || (queuedOperations.isEmpty() && maskedSnapshot.timeline.isEmpty())) {
        baseSnapshot =
            baseSnapshot
                .buildUpon()
                .setTimeline(receiverTimeline)
                .setCurrentWindowIndex(receiverWindowIndex)
                .setMaskedPositionMs(C.TIME_UNSET)
                .build();
        recomputeMaskedSnapshot();
      }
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
    // Wait for pending MediaQueue item fetches to complete before dispatching incremental
    // operations, so timelineTracker has mapped all synthetic UIDs from the preceding operation
    // to their receiver item IDs. Operations that replace the entire queue (such as
    // SetMediaItemsOperation) do not depend on prior receiver item IDs and can execute
    // immediately.
    if (!queuedOperations.peekFirst().replacesPreviousOperations()
        && timelineTracker.hasPendingQueueFetches()) {
      return;
    }
    if (CastUtils.hasQueueEnded(remoteMediaClient)) {
      if (isReloadingFromQueueEnd) {
        return;
      }
      while (!queuedOperations.isEmpty()) {
        QueuedOperation head = queuedOperations.peekFirst();
        CastPlayerStateSnapshot targetSnapshot =
            head.createMaskedSnapshot(baseSnapshot, timelineTracker);
        // If the operation clears the retained timeline or only mutates an already-ended playlist
        // without initiating playback, complete it locally without calling the receiver so the
        // player stays in STATE_ENDED (or transitions to STATE_IDLE if the timeline becomes empty).
        if (targetSnapshot.timeline.isEmpty() || !head.shouldReloadOnQueueEnd(baseSnapshot)) {
          queuedOperations.removeFirst();
          baseSnapshot = targetSnapshot.buildUpon().setMaskedPositionMs(C.TIME_UNSET).build();
          recomputeMaskedSnapshot();
          continue;
        }
        // Otherwise, reload the target timeline onto the receiver to start or resume playback.
        activeOperation = head;
        isReloadingFromQueueEnd = true;
        MediaQueueItem[] itemsToLoad = timelineTracker.toMediaQueueItems(targetSnapshot.timeline);
        QueuedOperation.executeLoad(
                remoteMediaClient,
                itemsToLoad,
                playerTransferStateSupplier.get(),
                targetSnapshot.currentWindowIndex,
                head.getReloadStartPositionMs())
            .setResultCallback(mediaChannelResult ->
                onOperationResult(head, mediaChannelResult, remoteMediaClient));
        return;
      }
      return;
    }
    // When the receiver timeline is fully fetched and no local operation is in flight, any
    // target item UID from a previously completed operation has already been mapped to a
    // receiver item ID. If the next queued operation still cannot execute, its target item no
    // longer exists on the receiver (for example, because another sender removed it), so drop
    // it to avoid permanently blocking subsequent operations.
    boolean droppedOperation = false;
    while (!queuedOperations.isEmpty()
        && !queuedOperations.peekFirst().canExecute(timelineTracker, remoteMediaClient)) {
      QueuedOperation dropped = queuedOperations.removeFirst();
      droppedOperation = true;
      Log.w(
          TAG,
          "Dropping queued operation because its target item is not present on the receiver: "
              + dropped.getName());
    }
    if (droppedOperation) {
      recomputeMaskedSnapshot();
    }
    if (queuedOperations.isEmpty()) {
      return;
    }
    QueuedOperation head = queuedOperations.peekFirst();
    activeOperation = head;
    head.execute(remoteMediaClient, timelineTracker, playerTransferStateSupplier.get())
        .setResultCallback(
            mediaChannelResult -> onOperationResult(head, mediaChannelResult, remoteMediaClient));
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
    boolean isError =
        status != null && !status.isSuccess() && status.getStatusCode() != CastStatusCodes.REPLACED;
    if (isError) {
      isReloadingFromQueueEnd = false;
      CastUtils.logOperationFailedIfStatusError(TAG, operation.getName(), mediaChannelResult);
      queuedOperations.clear();
      maskedSnapshot = baseSnapshot;
      onStateChangedListener.onStateSnapshotChanged(
          maskedSnapshot, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
      return;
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
}
