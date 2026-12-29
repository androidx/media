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

import static androidx.media3.cast.CastTimeline.ItemData.UNKNOWN_CONTENT_ID;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static java.lang.Math.max;
import static java.lang.Math.min;

import androidx.media3.cast.CastTimeline.ItemData;
import androidx.media3.cast.CastTimeline.ItemUid;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.PlayerTransferState;
import androidx.media3.common.Timeline;
import androidx.media3.common.util.Util;
import com.google.android.gms.cast.MediaLiveSeekableRange;
import com.google.android.gms.cast.MediaLoadRequestData;
import com.google.android.gms.cast.MediaQueueData;
import com.google.android.gms.cast.MediaQueueItem;
import com.google.android.gms.cast.MediaSeekOptions;
import com.google.android.gms.cast.MediaStatus;
import com.google.android.gms.cast.framework.media.RemoteMediaClient;
import com.google.android.gms.cast.framework.media.RemoteMediaClient.MediaChannelResult;
import com.google.android.gms.common.api.PendingResult;
import com.google.common.collect.ImmutableList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Encapsulates a mutating operation on the Cast media queue, playback position, or playback state.
 */
/* package */ abstract class QueuedOperation {

  /** Returns a human-readable label for logging. */
  public abstract String getName();

  /** Returns whether this is a playback-state operation rather than a queue/timeline operation. */
  public boolean isPlaybackStateOperation() {
    return false;
  }

  /**
   * Returns whether this operation replaces all prior pending operations (for example, {@link
   * SetMediaItemsOperation}).
   */
  public boolean replacesPreviousOperations() {
    return false;
  }

  /**
   * Returns whether this operation should reload the queue onto the receiver when dispatched after
   * the receiver queue has ended.
   *
   * <p>Operations that only mutate an existing ended playlist (such as adding, moving, or removing
   * items) return {@code false} so that they are applied locally while keeping the player in {@link
   * Player#STATE_ENDED}. Operations that initiate or resume playback (such as {@link
   * SetMediaItemsOperation}, {@link SeekOperation}, or {@link AddMediaItemsOperation} on an empty
   * timeline) return {@code true}.
   */
  public boolean shouldReloadOnQueueEnd(CastPlayerStateSnapshot baseSnapshot) {
    return false;
  }

  /**
   * Returns the start position in milliseconds (or {@link C#TIME_UNSET} for the item's default
   * position) to pass to {@link #executeLoad} when reloading the queue after it has ended.
   */
  public long getReloadStartPositionMs() {
    return C.TIME_UNSET;
  }

  /**
   * Returns whether dispatching this operation must wait until all pending {@code MediaQueue} item
   * fetches have completed so receiver item IDs are resolved.
   */
  public boolean requiresCompleteTimeline() {
    return true;
  }

  /**
   * Returns whether executing this operation dispatches a {@code load()} request that replaces the
   * receiver's media session.
   */
  public boolean executesLoad(RemoteMediaClient remoteMediaClient) {
    return false;
  }

  /**
   * Applies this operation's optimistic changes onto {@code snapshot} and returns the resulting
   * {@link CastPlayerStateSnapshot}.
   */
  public abstract CastPlayerStateSnapshot createMaskedSnapshot(
      CastPlayerStateSnapshot snapshot, CastTimelineTracker timelineTracker);

  /**
   * Returns whether the operation is ready to be executed.
   *
   * <p>For example, an operation is not ready to be executed if it targets an item whose synthetic
   * UID has not yet been mapped to a receiver item ID (such as when a preceding {@link
   * AddMediaItemsOperation} or {@link SetMediaItemsOperation} has not yet been confirmed by the
   * receiver).
   */
  public abstract boolean canExecute(
      CastTimelineTracker timelineTracker, RemoteMediaClient remoteMediaClient);

  /**
   * Executes the operation and returns the {@link PendingResult}.
   *
   * @param remoteMediaClient The {@link RemoteMediaClient} on which to execute the operation.
   * @param timelineTracker The {@link CastTimelineTracker} used to resolve or register items.
   * @param playerTransferState The {@link PlayerTransferState} at the moment of execution, for
   *     operations that require the current player state when dispatched.
   */
  public abstract PendingResult<MediaChannelResult> execute(
      RemoteMediaClient remoteMediaClient,
      CastTimelineTracker timelineTracker,
      PlayerTransferState playerTransferState);

  /* package */ static PendingResult<MediaChannelResult> executeLoad(
      RemoteMediaClient remoteMediaClient,
      MediaQueueItem[] queueItems,
      PlayerTransferState playerTransferState,
      int startIndex,
      long startPositionMs) {
    // Pass PLAY_POSITION_UNASSIGNED for C.TIME_UNSET so the receiver starts at the item's natural
    // default position (0 for VOD, or the live edge for live streams whose DVR window is not yet
    // known in the local timeline).
    long playPositionMs =
        startPositionMs != C.TIME_UNSET
            ? startPositionMs
            : MediaLoadRequestData.PLAY_POSITION_UNASSIGNED;
    MediaQueueData mediaQueueData =
        new MediaQueueData.Builder()
            .setItems(Arrays.asList(queueItems))
            .setStartIndex(startIndex)
            .setRepeatMode(toCastRepeatMode(playerTransferState.getRepeatMode()))
            .setStartTime(playPositionMs)
            .build();
    MediaLoadRequestData loadRequestData =
        new MediaLoadRequestData.Builder()
            .setAutoplay(playerTransferState.getPlayWhenReady())
            .setMediaInfo(queueItems[startIndex].getMedia())
            .setQueueData(mediaQueueData)
            .setCurrentTime(playPositionMs)
            .setPlaybackRate(playerTransferState.getPlaybackParameters().speed)
            .build();
    return remoteMediaClient.load(loadRequestData);
  }

  private static int toCastRepeatMode(@Player.RepeatMode int repeatMode) {
    switch (repeatMode) {
      case Player.REPEAT_MODE_ONE:
        return MediaStatus.REPEAT_MODE_REPEAT_SINGLE;
      case Player.REPEAT_MODE_ALL:
        return MediaStatus.REPEAT_MODE_REPEAT_ALL;
      case Player.REPEAT_MODE_OFF:
        return MediaStatus.REPEAT_MODE_REPEAT_OFF;
      default:
        throw new IllegalArgumentException();
    }
  }

  /**
   * Base operation for commands that register and insert new {@link MediaItem MediaItems} into the
   * queue.
   */
  /* package */ abstract static class MediaItemsInsertionOperation extends QueuedOperation {
    protected final ImmutableList<MediaItem> mediaItems;
    private ImmutableList<ItemUid> itemUids;
    protected MediaQueueItem[] queueItems;

    protected MediaItemsInsertionOperation(ImmutableList<MediaItem> mediaItems) {
      this.mediaItems = mediaItems;
      this.itemUids = ImmutableList.of();
      this.queueItems = new MediaQueueItem[0];
    }

    protected final CastTimeline registerAndCreateMaskingTimeline(
        CastTimeline currentTimeline, int index, CastTimelineTracker timelineTracker) {
      if (itemUids.isEmpty() && !mediaItems.isEmpty()) {
        CastTimelineTracker.RegisteredMediaItems registeredItems =
            timelineTracker.registerMediaItems(mediaItems);
        this.itemUids = registeredItems.itemUids;
        this.queueItems = registeredItems.queueItems;
      }
      return createMaskingTimeline(currentTimeline, index, itemUids, mediaItems);
    }

    private static CastTimeline createMaskingTimeline(
        CastTimeline currentTimeline,
        int index,
        List<ItemUid> itemUids,
        List<MediaItem> mediaItems) {
      checkArgument(itemUids.size() == mediaItems.size());
      int currentWindowCount = currentTimeline.getWindowCount();
      int insertIndex = min(max(0, index), currentWindowCount);
      int addedCount = mediaItems.size();
      int newWindowCount = currentWindowCount + addedCount;
      if (newWindowCount == 0) {
        return CastTimeline.EMPTY_CAST_TIMELINE;
      }

      List<ItemUid> newUids = new ArrayList<>(newWindowCount);
      Map<ItemUid, ItemData> newItemIdToData = new HashMap<>();
      Timeline.Window window = new Timeline.Window();

      for (int i = 0; i < currentWindowCount; i++) {
        ItemUid uid = (ItemUid) currentTimeline.getWindow(i, window).uid;
        newItemIdToData.put(
            uid,
            new ItemData(
                window.durationUs,
                window.defaultPositionUs,
                window.isLive(),
                window.isSeekable,
                window.mediaItem,
                UNKNOWN_CONTENT_ID));
      }

      for (int i = 0; i < insertIndex; i++) {
        newUids.add((ItemUid) currentTimeline.getWindow(i, window).uid);
      }

      for (int i = 0; i < addedCount; i++) {
        ItemUid uid = itemUids.get(i);
        if (currentTimeline.getIndexOfPeriod(uid) != C.INDEX_UNSET) {
          // Receiver status updates can arrive before the PendingResult callback for
          // queueInsertItems. Skip items that are already present in currentTimeline to avoid
          // inserting them a second time when recomputing the masked snapshot.
          continue;
        }
        MediaItem mediaItem = mediaItems.get(i);
        boolean isLive = !mediaItem.liveConfiguration.equals(MediaItem.LiveConfiguration.UNSET);
        long durationUs =
            !isLive && mediaItem.mediaMetadata.durationMs != null
                ? Util.msToUs(mediaItem.mediaMetadata.durationMs)
                : C.TIME_UNSET;
        boolean isSeekable = durationUs != C.TIME_UNSET;
        newUids.add(uid);
        newItemIdToData.put(
            uid,
            new ItemData(
                durationUs,
                /* defaultPositionUs= */ mediaItem.clippingConfiguration.startPositionUs,
                isLive,
                isSeekable,
                mediaItem,
                UNKNOWN_CONTENT_ID));
      }

      for (int i = insertIndex; i < currentWindowCount; i++) {
        newUids.add((ItemUid) currentTimeline.getWindow(i, window).uid);
      }

      if (newUids.size() == currentWindowCount) {
        return currentTimeline;
      }

      return new CastTimeline(newUids, newItemIdToData);
    }
  }

  /** Command for {@code setMediaItems(...)}. */
  public static final class SetMediaItemsOperation extends MediaItemsInsertionOperation {
    private final int startIndex;
    private final long startPositionMs;

    public SetMediaItemsOperation(
        ImmutableList<MediaItem> mediaItems, int startIndex, long startPositionMs) {
      super(mediaItems);
      this.startIndex = mediaItems.isEmpty() ? 0 : min(startIndex, mediaItems.size() - 1);
      this.startPositionMs = startPositionMs;
    }

    @Override
    public String getName() {
      return "Load";
    }

    @Override
    public boolean replacesPreviousOperations() {
      return true;
    }

    @Override
    public boolean shouldReloadOnQueueEnd(CastPlayerStateSnapshot baseSnapshot) {
      return true;
    }

    @Override
    public long getReloadStartPositionMs() {
      return startPositionMs;
    }

    @Override
    public boolean requiresCompleteTimeline() {
      return false;
    }

    @Override
    public boolean executesLoad(RemoteMediaClient remoteMediaClient) {
      return true;
    }

    @Override
    public CastPlayerStateSnapshot createMaskedSnapshot(
        CastPlayerStateSnapshot snapshot, CastTimelineTracker timelineTracker) {
      CastTimeline maskedTimeline =
          registerAndCreateMaskingTimeline(
              CastTimeline.EMPTY_CAST_TIMELINE, /* index= */ 0, timelineTracker);
      long maskedPositionMs =
          startPositionMs != C.TIME_UNSET
              ? startPositionMs
              : maskedTimeline.isEmpty()
                  ? 0L
                  : maskedTimeline
                      .getWindow(startIndex, new Timeline.Window())
                      .getDefaultPositionMs();
      return snapshot
          .buildUpon()
          .setTimeline(maskedTimeline)
          .setCurrentWindowIndex(startIndex)
          .setMaskedPositionMs(maskedPositionMs)
          .build();
    }

    @Override
    public boolean canExecute(
        CastTimelineTracker timelineTracker, RemoteMediaClient remoteMediaClient) {
      return true;
    }

    @Override
    public PendingResult<MediaChannelResult> execute(
        RemoteMediaClient remoteMediaClient,
        CastTimelineTracker timelineTracker,
        PlayerTransferState playerTransferState) {
      return executeLoad(
          remoteMediaClient, queueItems, playerTransferState, startIndex, startPositionMs);
    }
  }

  /** Command for {@code addMediaItems(...)}. */
  public static final class AddMediaItemsOperation extends MediaItemsInsertionOperation {
    private final @Nullable Object insertBeforePeriodUid;

    public AddMediaItemsOperation(
        @Nullable Object insertBeforePeriodUid, ImmutableList<MediaItem> mediaItems) {
      super(mediaItems);
      this.insertBeforePeriodUid = insertBeforePeriodUid;
    }

    @Override
    public String getName() {
      return "Insert items";
    }

    @Override
    public boolean shouldReloadOnQueueEnd(CastPlayerStateSnapshot baseSnapshot) {
      return baseSnapshot.timeline.isEmpty();
    }

    @Override
    public boolean executesLoad(RemoteMediaClient remoteMediaClient) {
      return isReceiverQueueEmpty(remoteMediaClient);
    }

    @Override
    public CastPlayerStateSnapshot createMaskedSnapshot(
        CastPlayerStateSnapshot snapshot, CastTimelineTracker timelineTracker) {
      CastTimeline currentTimeline = snapshot.timeline;
      int effectiveIndex;
      if (currentTimeline.isEmpty()) {
        effectiveIndex = 0;
      } else if (insertBeforePeriodUid != null) {
        effectiveIndex = currentTimeline.getIndexOfPeriod(insertBeforePeriodUid);
        if (effectiveIndex == C.INDEX_UNSET) {
          return snapshot;
        }
      } else {
        effectiveIndex = currentTimeline.getWindowCount();
      }
      Timeline.Window window = new Timeline.Window();
      @Nullable Object playingUid =
          !currentTimeline.isEmpty()
              ? currentTimeline.getWindow(snapshot.currentWindowIndex, window).uid
              : null;
      CastTimeline newTimeline =
          registerAndCreateMaskingTimeline(currentTimeline, effectiveIndex, timelineTracker);
      if (newTimeline.equals(currentTimeline)) {
        return snapshot;
      }
      int newWindowIndex = 0;
      if (playingUid != null) {
        int idx = newTimeline.getIndexOfPeriod(playingUid);
        newWindowIndex = idx != C.INDEX_UNSET ? idx : 0;
      }
      long maskedPositionMs =
          currentTimeline.isEmpty()
              ? newTimeline.getWindow(0, window).getDefaultPositionMs()
              : snapshot.maskedPositionMs;
      return snapshot
          .buildUpon()
          .setTimeline(newTimeline)
          .setCurrentWindowIndex(newWindowIndex)
          .setMaskedPositionMs(maskedPositionMs)
          .build();
    }

    @Override
    public boolean canExecute(
        CastTimelineTracker timelineTracker, RemoteMediaClient remoteMediaClient) {
      if (isReceiverQueueEmpty(remoteMediaClient)) {
        return true;
      }
      if (insertBeforePeriodUid != null) {
        return timelineTracker.getReceiverItemId(insertBeforePeriodUid)
            != MediaQueueItem.INVALID_ITEM_ID;
      }
      return true;
    }

    @Override
    public PendingResult<MediaChannelResult> execute(
        RemoteMediaClient remoteMediaClient,
        CastTimelineTracker timelineTracker,
        PlayerTransferState playerTransferState) {
      if (isReceiverQueueEmpty(remoteMediaClient)) {
        return executeLoad(
            remoteMediaClient,
            queueItems,
            playerTransferState,
            /* startIndex= */ 0,
            /* startPositionMs= */ C.TIME_UNSET);
      }
      int insertBeforeItemId =
          insertBeforePeriodUid != null
              ? timelineTracker.getReceiverItemId(insertBeforePeriodUid)
              : MediaQueueItem.INVALID_ITEM_ID;
      return remoteMediaClient.queueInsertItems(
          queueItems, insertBeforeItemId, /* customData= */ null);
    }

    private static boolean isReceiverQueueEmpty(RemoteMediaClient remoteMediaClient) {
      return remoteMediaClient.getMediaStatus() == null
          || remoteMediaClient.getMediaQueue() == null
          || remoteMediaClient.getMediaQueue().getItemIds().length == 0;
    }
  }

  /** Command for {@code moveMediaItems(...)}. */
  public static final class MoveMediaItemsOperation extends QueuedOperation {
    private final ImmutableList<Object> uidsToMove;
    private final @Nullable Object insertBeforePeriodUid;

    public MoveMediaItemsOperation(
        List<Object> uidsToMove, @Nullable Object insertBeforePeriodUid) {
      this.uidsToMove = ImmutableList.copyOf(uidsToMove);
      this.insertBeforePeriodUid = insertBeforePeriodUid;
    }

    @Override
    public String getName() {
      return "Reorder items";
    }

    @Override
    public CastPlayerStateSnapshot createMaskedSnapshot(
        CastPlayerStateSnapshot snapshot, CastTimelineTracker timelineTracker) {
      CastTimeline currentTimeline = snapshot.timeline;
      int playlistSize = currentTimeline.getWindowCount();
      if (playlistSize == 0 || uidsToMove.isEmpty()) {
        return snapshot;
      }
      if (insertBeforePeriodUid != null
          && currentTimeline.getIndexOfPeriod(insertBeforePeriodUid) == C.INDEX_UNSET) {
        return snapshot;
      }

      List<ItemUid> currentUids = new ArrayList<>(playlistSize);
      List<ItemUid> remainingUids = new ArrayList<>(playlistSize);
      Map<ItemUid, ItemData> newItemIdToData = new HashMap<>();
      Timeline.Window window = new Timeline.Window();

      for (int i = 0; i < playlistSize; i++) {
        ItemUid uid = (ItemUid) currentTimeline.getWindow(i, window).uid;
        currentUids.add(uid);
        if (!uidsToMove.contains(uid)) {
          remainingUids.add(uid);
        }
        newItemIdToData.put(
            uid,
            new ItemData(
                window.durationUs,
                window.defaultPositionUs,
                window.isLive(),
                window.isSeekable,
                window.mediaItem,
                UNKNOWN_CONTENT_ID));
      }

      List<ItemUid> movedUids = new ArrayList<>(uidsToMove.size());
      for (int i = 0; i < uidsToMove.size(); i++) {
        Object uid = uidsToMove.get(i);
        if (uid instanceof ItemUid && newItemIdToData.containsKey(uid)) {
          movedUids.add((ItemUid) uid);
        }
      }
      if (movedUids.isEmpty()) {
        return snapshot;
      }

      int insertPos =
          insertBeforePeriodUid != null
              ? remainingUids.indexOf(insertBeforePeriodUid)
              : remainingUids.size();
      if (insertPos == -1) {
        return snapshot;
      }
      remainingUids.addAll(insertPos, movedUids);

      if (remainingUids.equals(currentUids)) {
        return snapshot;
      }

      Object playingUid = currentUids.get(snapshot.currentWindowIndex);
      CastTimeline newTimeline = new CastTimeline(remainingUids, newItemIdToData);
      int idx = newTimeline.getIndexOfPeriod(playingUid);
      int newWindowIndex = idx != C.INDEX_UNSET ? idx : 0;
      return snapshot
          .buildUpon()
          .setTimeline(newTimeline)
          .setCurrentWindowIndex(newWindowIndex)
          .build();
    }

    @Override
    public boolean canExecute(
        CastTimelineTracker timelineTracker, RemoteMediaClient remoteMediaClient) {
      if (remoteMediaClient.getMediaStatus() == null) {
        return false;
      }
      for (Object uid : uidsToMove) {
        if (timelineTracker.getReceiverItemId(uid) == MediaQueueItem.INVALID_ITEM_ID) {
          return false;
        }
      }
      if (insertBeforePeriodUid != null
          && timelineTracker.getReceiverItemId(insertBeforePeriodUid)
              == MediaQueueItem.INVALID_ITEM_ID) {
        return false;
      }
      return true;
    }

    @Override
    public PendingResult<MediaChannelResult> execute(
        RemoteMediaClient remoteMediaClient,
        CastTimelineTracker timelineTracker,
        PlayerTransferState playerTransferState) {
      int[] receiverUids = new int[uidsToMove.size()];
      for (int i = 0; i < uidsToMove.size(); i++) {
        receiverUids[i] = timelineTracker.getReceiverItemId(uidsToMove.get(i));
      }
      int receiverInsertBeforeId =
          insertBeforePeriodUid != null
              ? timelineTracker.getReceiverItemId(insertBeforePeriodUid)
              : MediaQueueItem.INVALID_ITEM_ID;
      return remoteMediaClient.queueReorderItems(
          receiverUids, receiverInsertBeforeId, /* customData= */ null);
    }
  }

  /** Command for {@code removeMediaItems(...)}. */
  public static final class RemoveMediaItemsOperation extends QueuedOperation {
    private final ImmutableList<Object> uidsToRemove;

    public RemoveMediaItemsOperation(List<Object> uidsToRemove) {
      this.uidsToRemove = ImmutableList.copyOf(uidsToRemove);
    }

    @Override
    public String getName() {
      return "Remove items";
    }

    @Override
    public CastPlayerStateSnapshot createMaskedSnapshot(
        CastPlayerStateSnapshot snapshot, CastTimelineTracker timelineTracker) {
      CastTimeline currentTimeline = snapshot.timeline;
      if (currentTimeline.isEmpty() || uidsToRemove.isEmpty()) {
        return snapshot;
      }
      int currentWindowCount = currentTimeline.getWindowCount();
      int currentWindowIndex = snapshot.currentWindowIndex;
      Timeline.Window window = new Timeline.Window();
      Object playingUid = currentTimeline.getWindow(currentWindowIndex, window).uid;
      boolean playingPeriodRemoved = uidsToRemove.contains(playingUid);

      List<ItemUid> newUids = new ArrayList<>(currentWindowCount);
      Map<ItemUid, ItemData> newItemIdToData = new HashMap<>();
      int removedBefore = 0;
      int removedCount = 0;

      for (int i = 0; i < currentWindowCount; i++) {
        ItemUid uid = (ItemUid) currentTimeline.getWindow(i, window).uid;
        if (uidsToRemove.contains(uid)) {
          removedCount++;
          if (i < currentWindowIndex) {
            removedBefore++;
          }
          continue;
        }
        newUids.add(uid);
        newItemIdToData.put(
            uid,
            new ItemData(
                window.durationUs,
                window.defaultPositionUs,
                window.isLive(),
                window.isSeekable,
                window.mediaItem,
                UNKNOWN_CONTENT_ID));
      }

      if (removedCount == 0) {
        return snapshot;
      }

      CastTimeline newTimeline =
          newUids.isEmpty()
              ? CastTimeline.EMPTY_CAST_TIMELINE
              : new CastTimeline(newUids, newItemIdToData);
      int newWindowIndex =
          !newTimeline.isEmpty()
              ? min(currentWindowIndex - removedBefore, newTimeline.getWindowCount() - 1)
              : 0;
      long newMaskedPositionMs =
          playingPeriodRemoved
              ? (!newTimeline.isEmpty()
                  ? newTimeline.getWindow(newWindowIndex, window).getDefaultPositionMs()
                  : 0L)
              : snapshot.maskedPositionMs;
      return snapshot
          .buildUpon()
          .setTimeline(newTimeline)
          .setCurrentWindowIndex(newWindowIndex)
          .setMaskedPositionMs(newMaskedPositionMs)
          .build();
    }

    @Override
    public boolean canExecute(
        CastTimelineTracker timelineTracker, RemoteMediaClient remoteMediaClient) {
      if (remoteMediaClient.getMediaStatus() == null) {
        return false;
      }
      for (Object uid : uidsToRemove) {
        if (timelineTracker.getReceiverItemId(uid) == MediaQueueItem.INVALID_ITEM_ID) {
          return false;
        }
      }
      return true;
    }

    @Override
    public PendingResult<MediaChannelResult> execute(
        RemoteMediaClient remoteMediaClient,
        CastTimelineTracker timelineTracker,
        PlayerTransferState playerTransferState) {
      int[] receiverUids = new int[uidsToRemove.size()];
      for (int i = 0; i < uidsToRemove.size(); i++) {
        receiverUids[i] = timelineTracker.getReceiverItemId(uidsToRemove.get(i));
      }
      return remoteMediaClient.queueRemoveItems(receiverUids, /* customData= */ null);
    }
  }

  /** Command for {@code seekTo(...)}. */
  public static final class SeekOperation extends QueuedOperation {
    private final long positionMs;
    private final Object targetPeriodUid;
    private final boolean isWindowChange;

    /**
     * The target window's default position in milliseconds, populated by {@link
     * #createMaskedSnapshot} before {@link #execute} is called.
     */
    private long resolvedDefaultPositionMs;

    public SeekOperation(long positionMs, Object targetPeriodUid, boolean isWindowChange) {
      this.positionMs = positionMs;
      this.targetPeriodUid = targetPeriodUid;
      this.isWindowChange = isWindowChange;
      this.resolvedDefaultPositionMs = 0L;
    }

    @Override
    public String getName() {
      return "Seek";
    }

    @Override
    public boolean shouldReloadOnQueueEnd(CastPlayerStateSnapshot baseSnapshot) {
      return baseSnapshot.timeline.getIndexOfPeriod(targetPeriodUid) != C.INDEX_UNSET;
    }

    @Override
    public long getReloadStartPositionMs() {
      return positionMs;
    }

    @Override
    public boolean requiresCompleteTimeline() {
      return isWindowChange;
    }

    @Override
    public CastPlayerStateSnapshot createMaskedSnapshot(
        CastPlayerStateSnapshot snapshot, CastTimelineTracker timelineTracker) {
      resolvedDefaultPositionMs = 0L;
      CastTimeline timeline = snapshot.timeline;
      if (timeline.isEmpty()) {
        return snapshot
            .buildUpon()
            .setMaskedPositionMs(positionMs != C.TIME_UNSET ? positionMs : 0L)
            .build();
      }
      int resolvedIndex = timeline.getIndexOfPeriod(targetPeriodUid);
      if (resolvedIndex != C.INDEX_UNSET) {
        resolvedDefaultPositionMs =
            timeline.getWindow(resolvedIndex, new Timeline.Window()).getDefaultPositionMs();
        long maskedPositionMs = positionMs != C.TIME_UNSET ? positionMs : resolvedDefaultPositionMs;
        return snapshot
            .buildUpon()
            .setCurrentWindowIndex(resolvedIndex)
            .setMaskedPositionMs(maskedPositionMs)
            .build();
      }
      return snapshot.buildUpon().setMaskedPositionMs(C.TIME_UNSET).build();
    }

    @Override
    public boolean canExecute(
        CastTimelineTracker timelineTracker, RemoteMediaClient remoteMediaClient) {
      if (remoteMediaClient.getMediaStatus() == null) {
        return false;
      }
      if (isWindowChange) {
        return timelineTracker.getReceiverItemId(targetPeriodUid) != MediaQueueItem.INVALID_ITEM_ID;
      }
      return true;
    }

    @Override
    public PendingResult<MediaChannelResult> execute(
        RemoteMediaClient remoteMediaClient,
        CastTimelineTracker timelineTracker,
        PlayerTransferState playerTransferState) {
      if (isWindowChange) {
        int receiverItemId = timelineTracker.getReceiverItemId(targetPeriodUid);
        // Pass PLAY_POSITION_UNASSIGNED for C.TIME_UNSET so the receiver starts at the item's
        // natural default position (0 for VOD, or the live edge for live streams whose DVR window
        // is not yet known in the local timeline).
        long playPositionMs =
            positionMs != C.TIME_UNSET ? positionMs : MediaLoadRequestData.PLAY_POSITION_UNASSIGNED;
        return remoteMediaClient.queueJumpToItem(
            receiverItemId, playPositionMs, /* customData= */ null);
      }
      long windowPositionMs = positionMs != C.TIME_UNSET ? positionMs : resolvedDefaultPositionMs;
      long liveSeekableRangeStartMs = CastUtils.getLiveSeekableRangeStartMs(remoteMediaClient);
      long seekPositionMs;
      boolean isSeekToInfinite = false;
      if (liveSeekableRangeStartMs != C.TIME_UNSET) {
        MediaLiveSeekableRange liveSeekableRange =
            checkNotNull(remoteMediaClient.getMediaStatus()).getLiveSeekableRange();
        checkNotNull(liveSeekableRange);
        // For active seekable live streams, resolvedDefaultPositionMs is the window duration
        // (endTime - startTime), so adding liveSeekableRangeStartMs targets the live edge; for
        // finished static live streams, resolvedDefaultPositionMs is 0, targeting
        // liveSeekableRangeStartMs.
        seekPositionMs = liveSeekableRangeStartMs + windowPositionMs;
        // Request seek-to-infinite when seeking to the default position or at/beyond the live edge
        // of an ongoing live stream so the receiver snaps to the live edge.
        isSeekToInfinite =
            !liveSeekableRange.isLiveDone()
                && (positionMs == C.TIME_UNSET
                    || seekPositionMs >= remoteMediaClient.getApproximateLiveSeekableRangeEnd());
      } else {
        seekPositionMs = windowPositionMs;
      }
      return remoteMediaClient.seek(
          new MediaSeekOptions.Builder()
              .setPosition(seekPositionMs)
              .setIsSeekToInfinite(isSeekToInfinite)
              .build());
    }
  }

  /** Command for {@code setPlayWhenReady(...)}. */
  public static final class SetPlayWhenReadyOperation extends QueuedOperation {
    private final boolean playWhenReady;

    public SetPlayWhenReadyOperation(boolean playWhenReady) {
      this.playWhenReady = playWhenReady;
    }

    @Override
    public String getName() {
      return playWhenReady ? "Play" : "Pause";
    }

    @Override
    public boolean isPlaybackStateOperation() {
      return true;
    }

    @Override
    public boolean requiresCompleteTimeline() {
      return false;
    }

    @Override
    public CastPlayerStateSnapshot createMaskedSnapshot(
        CastPlayerStateSnapshot snapshot, CastTimelineTracker timelineTracker) {
      return snapshot.buildUpon().setPlayWhenReady(playWhenReady).build();
    }

    @Override
    public boolean canExecute(
        CastTimelineTracker timelineTracker, RemoteMediaClient remoteMediaClient) {
      return remoteMediaClient.getMediaStatus() != null
          && !CastUtils.hasQueueEnded(remoteMediaClient);
    }

    @Override
    public PendingResult<MediaChannelResult> execute(
        RemoteMediaClient remoteMediaClient,
        CastTimelineTracker timelineTracker,
        PlayerTransferState playerTransferState) {
      return playWhenReady ? remoteMediaClient.play() : remoteMediaClient.pause();
    }
  }

  /** Command for {@code setRepeatMode(...)}. */
  public static final class SetRepeatModeOperation extends QueuedOperation {
    private final @Player.RepeatMode int repeatMode;
    private final int castRepeatMode;

    public SetRepeatModeOperation(@Player.RepeatMode int repeatMode) {
      this.repeatMode = repeatMode;
      this.castRepeatMode = toCastRepeatMode(repeatMode);
    }

    @Override
    public String getName() {
      return "Set repeat mode";
    }

    @Override
    public boolean isPlaybackStateOperation() {
      return true;
    }

    @Override
    public boolean requiresCompleteTimeline() {
      return false;
    }

    @Override
    public CastPlayerStateSnapshot createMaskedSnapshot(
        CastPlayerStateSnapshot snapshot, CastTimelineTracker timelineTracker) {
      return snapshot.buildUpon().setRepeatMode(repeatMode).build();
    }

    @Override
    public boolean canExecute(
        CastTimelineTracker timelineTracker, RemoteMediaClient remoteMediaClient) {
      return remoteMediaClient.getMediaStatus() != null
          && !CastUtils.hasQueueEnded(remoteMediaClient);
    }

    @Override
    public PendingResult<MediaChannelResult> execute(
        RemoteMediaClient remoteMediaClient,
        CastTimelineTracker timelineTracker,
        PlayerTransferState playerTransferState) {
      return remoteMediaClient.queueSetRepeatMode(castRepeatMode, /* customData= */ null);
    }
  }
}
