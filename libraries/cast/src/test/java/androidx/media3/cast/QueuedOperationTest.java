/*
 * Copyright (C) 2026 The Android Open Source Project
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

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import androidx.media3.cast.CastTimeline.ItemData;
import androidx.media3.cast.CastTimeline.ItemUid;
import androidx.media3.cast.QueuedOperation.AddMediaItemsOperation;
import androidx.media3.cast.QueuedOperation.MoveMediaItemsOperation;
import androidx.media3.cast.QueuedOperation.RemoveMediaItemsOperation;
import androidx.media3.cast.QueuedOperation.SeekOperation;
import androidx.media3.cast.QueuedOperation.SetMediaItemsOperation;
import androidx.media3.cast.QueuedOperation.SetPlayWhenReadyOperation;
import androidx.media3.cast.QueuedOperation.SetRepeatModeOperation;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Player;
import androidx.media3.common.PlayerTransferState;
import androidx.media3.common.Timeline;
import androidx.media3.common.Timeline.Window;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.android.gms.cast.MediaInfo;
import com.google.android.gms.cast.MediaLiveSeekableRange;
import com.google.android.gms.cast.MediaLoadRequestData;
import com.google.android.gms.cast.MediaQueueItem;
import com.google.android.gms.cast.MediaSeekOptions;
import com.google.android.gms.cast.MediaStatus;
import com.google.android.gms.cast.framework.media.MediaQueue;
import com.google.android.gms.cast.framework.media.RemoteMediaClient;
import com.google.android.gms.cast.framework.media.RemoteMediaClient.MediaChannelResult;
import com.google.android.gms.common.api.PendingResult;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import java.util.HashMap;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;

/** Unit tests for {@link QueuedOperation}. */
@RunWith(AndroidJUnit4.class)
public final class QueuedOperationTest {

  private CastTimelineTracker timelineTracker;

  @Before
  public void setUp() {
    timelineTracker = new CastTimelineTracker(new DefaultMediaItemConverter());
  }

  @Test
  public void setMediaItems_createMaskedSnapshot_createsSnapshotWithItemsStartIndexAndPosition() {
    MediaItem item1 = createMediaItem("id1");
    MediaItem item2 = createMediaItem("id2");
    SetMediaItemsOperation operation =
        new SetMediaItemsOperation(
            ImmutableList.of(item1, item2), /* startIndex= */ 1, /* startPositionMs= */ 12_345L);

    CastPlayerStateSnapshot snapshot =
        operation.createMaskedSnapshot(CastPlayerStateSnapshot.EMPTY, timelineTracker);

    assertThat(snapshot.currentWindowIndex).isEqualTo(1);
    assertThat(snapshot.maskedPositionMs).isEqualTo(12_345L);
    CastTimeline timeline = snapshot.timeline;
    assertThat(timeline.getWindowCount()).isEqualTo(2);
    Window window0 = timeline.getWindow(/* windowIndex= */ 0, new Window());
    Window window1 = timeline.getWindow(/* windowIndex= */ 1, new Window());
    assertThat(window0.mediaItem).isEqualTo(item1);
    assertThat(window0.durationUs).isEqualTo(C.TIME_UNSET);
    assertThat(window0.isSeekable).isFalse();
    assertThat(window0.isDynamic).isTrue();
    assertThat(window1.mediaItem).isEqualTo(item2);
    assertThat(window1.durationUs).isEqualTo(C.TIME_UNSET);
    assertThat(window1.isSeekable).isFalse();
    assertThat(window1.isDynamic).isTrue();
    assertThat(window0.uid).isNotEqualTo(window1.uid);
  }

  @Test
  public void setMediaItems_createMaskedSnapshot_withClippingConfiguration_setsDefaultPosition() {
    MediaItem item1 =
        createMediaItem("id1")
            .buildUpon()
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(5_000L).build())
            .build();
    MediaItem item2 = createMediaItem("id2");
    SetMediaItemsOperation operation =
        new SetMediaItemsOperation(
            ImmutableList.of(item1, item2), /* startIndex= */ 0, /* startPositionMs= */ 0L);

    CastPlayerStateSnapshot snapshot =
        operation.createMaskedSnapshot(CastPlayerStateSnapshot.EMPTY, timelineTracker);

    assertThat(snapshot.timeline.getWindowCount()).isEqualTo(2);
    Window window0 = snapshot.timeline.getWindow(/* windowIndex= */ 0, new Window());
    Window window1 = snapshot.timeline.getWindow(/* windowIndex= */ 1, new Window());
    assertThat(window0.defaultPositionUs).isEqualTo(5_000_000L);
    assertThat(window1.defaultPositionUs).isEqualTo(0L);
  }

  @Test
  public void setMediaItems_createMaskedSnapshot_withUnsetStartPosition_masksDefaultPosition() {
    MediaItem unclippedItem = createMediaItem("id1");
    MediaItem clippedItem =
        createMediaItem("id2")
            .buildUpon()
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(5_000L).build())
            .build();
    SetMediaItemsOperation unclippedOperation =
        new SetMediaItemsOperation(
            ImmutableList.of(unclippedItem, clippedItem),
            /* startIndex= */ 0,
            /* startPositionMs= */ C.TIME_UNSET);
    SetMediaItemsOperation clippedOperation =
        new SetMediaItemsOperation(
            ImmutableList.of(unclippedItem, clippedItem),
            /* startIndex= */ 1,
            /* startPositionMs= */ C.TIME_UNSET);

    CastPlayerStateSnapshot unclippedSnapshot =
        unclippedOperation.createMaskedSnapshot(CastPlayerStateSnapshot.EMPTY, timelineTracker);
    CastPlayerStateSnapshot clippedSnapshot =
        clippedOperation.createMaskedSnapshot(CastPlayerStateSnapshot.EMPTY, timelineTracker);

    assertThat(unclippedSnapshot.currentWindowIndex).isEqualTo(0);
    assertThat(unclippedSnapshot.maskedPositionMs).isEqualTo(0L);
    assertThat(clippedSnapshot.currentWindowIndex).isEqualTo(1);
    assertThat(clippedSnapshot.maskedPositionMs).isEqualTo(5_000L);
  }

  @Test
  public void setMediaItems_createMaskedSnapshot_withDurationMs_setsWindowDuration() {
    MediaItem item1 =
        createMediaItem("id1")
            .buildUpon()
            .setMediaMetadata(new MediaMetadata.Builder().setDurationMs(63_000L).build())
            .build();
    MediaItem item2 = createMediaItem("id2");
    SetMediaItemsOperation operation =
        new SetMediaItemsOperation(
            ImmutableList.of(item1, item2), /* startIndex= */ 0, /* startPositionMs= */ 0L);

    CastPlayerStateSnapshot snapshot =
        operation.createMaskedSnapshot(CastPlayerStateSnapshot.EMPTY, timelineTracker);

    Window window0 = snapshot.timeline.getWindow(/* windowIndex= */ 0, new Window());
    Window window1 = snapshot.timeline.getWindow(/* windowIndex= */ 1, new Window());
    assertThat(window0.durationUs).isEqualTo(63_000_000L);
    assertThat(window0.isSeekable).isTrue();
    assertThat(window0.isDynamic).isFalse();
    assertThat(window0.isLive()).isFalse();
    assertThat(window1.durationUs).isEqualTo(C.TIME_UNSET);
    assertThat(window1.isSeekable).isFalse();
    assertThat(window1.isDynamic).isTrue();
    assertThat(window1.isLive()).isFalse();
  }

  @Test
  public void
      setMediaItems_createMaskedSnapshot_withLiveConfiguration_setsWindowIsLiveAndUnsetDuration() {
    MediaItem liveItemWithDuration =
        createMediaItem("live1")
            .buildUpon()
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(5_000L).build())
            .setMediaMetadata(new MediaMetadata.Builder().setDurationMs(63_000L).build())
            .build();
    MediaItem liveItemWithoutDuration =
        createMediaItem("live2")
            .buildUpon()
            .setLiveConfiguration(
                new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(5_000L).build())
            .build();
    SetMediaItemsOperation operation =
        new SetMediaItemsOperation(
            ImmutableList.of(liveItemWithDuration, liveItemWithoutDuration),
            /* startIndex= */ 0,
            /* startPositionMs= */ 0L);

    CastPlayerStateSnapshot snapshot =
        operation.createMaskedSnapshot(CastPlayerStateSnapshot.EMPTY, timelineTracker);

    Window window0 = snapshot.timeline.getWindow(/* windowIndex= */ 0, new Window());
    Window window1 = snapshot.timeline.getWindow(/* windowIndex= */ 1, new Window());
    assertThat(window0.isLive()).isTrue();
    assertThat(window0.durationUs).isEqualTo(C.TIME_UNSET);
    assertThat(window0.isSeekable).isFalse();
    assertThat(window0.isDynamic).isTrue();
    assertThat(window1.isLive()).isTrue();
    assertThat(window1.durationUs).isEqualTo(C.TIME_UNSET);
    assertThat(window1.isSeekable).isFalse();
    assertThat(window1.isDynamic).isTrue();
  }

  @Test
  public void setMediaItems_createMaskedSnapshot_emptyList_createsEmptySnapshot() {
    SetMediaItemsOperation operation =
        new SetMediaItemsOperation(
            ImmutableList.of(), /* startIndex= */ 0, /* startPositionMs= */ 0L);

    CastPlayerStateSnapshot snapshot =
        operation.createMaskedSnapshot(CastPlayerStateSnapshot.EMPTY, timelineTracker);

    assertThat(snapshot.timeline.isEmpty()).isTrue();
    assertThat(snapshot.timeline.getWindowCount()).isEqualTo(0);
    assertThat(snapshot.currentWindowIndex).isEqualTo(0);
  }

  @Test
  public void addMediaItems_createMaskedSnapshot_prepend_insertsAtBeginningAndShiftsWindowIndex() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 1, "A", "B");
    Object uidA = initialSnapshot.timeline.getWindow(0, new Window()).uid;
    Object uidB = initialSnapshot.timeline.getWindow(1, new Window()).uid;
    MediaItem itemC = createMediaItem("C");
    AddMediaItemsOperation operation =
        new AddMediaItemsOperation(/* insertBeforePeriodUid= */ uidA, ImmutableList.of(itemC));

    CastPlayerStateSnapshot updatedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);

    CastTimeline updatedTimeline = updatedSnapshot.timeline;
    assertThat(updatedTimeline.getWindowCount()).isEqualTo(3);
    assertThat(getMediaIdAt(updatedTimeline, 0)).isEqualTo("C");
    assertThat(getMediaIdAt(updatedTimeline, 1)).isEqualTo("A");
    assertThat(getMediaIdAt(updatedTimeline, 2)).isEqualTo("B");
    assertThat(updatedTimeline.getWindow(1, new Window()).uid).isEqualTo(uidA);
    assertThat(updatedTimeline.getWindow(2, new Window()).uid).isEqualTo(uidB);
    // Playing item "B" moved from index 1 to index 2.
    assertThat(updatedSnapshot.currentWindowIndex).isEqualTo(2);
  }

  @Test
  public void addMediaItems_createMaskedSnapshot_middle_insertsAtGivenIndex() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A", "B");
    Object uidB = initialSnapshot.timeline.getWindow(1, new Window()).uid;
    MediaItem itemC = createMediaItem("C");
    AddMediaItemsOperation operation =
        new AddMediaItemsOperation(/* insertBeforePeriodUid= */ uidB, ImmutableList.of(itemC));

    CastPlayerStateSnapshot updatedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);

    assertThat(updatedSnapshot.timeline.getWindowCount()).isEqualTo(3);
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 0)).isEqualTo("A");
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 1)).isEqualTo("C");
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 2)).isEqualTo("B");
    assertThat(updatedSnapshot.currentWindowIndex).isEqualTo(0);
  }

  @Test
  public void addMediaItems_createMaskedSnapshot_append_insertsAtEnd() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A", "B");
    MediaItem itemC = createMediaItem("C");
    AddMediaItemsOperation operation =
        new AddMediaItemsOperation(/* insertBeforePeriodUid= */ null, ImmutableList.of(itemC));

    CastPlayerStateSnapshot updatedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);

    assertThat(updatedSnapshot.timeline.getWindowCount()).isEqualTo(3);
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 0)).isEqualTo("A");
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 1)).isEqualTo("B");
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 2)).isEqualTo("C");
  }

  @Test
  public void addMediaItems_createMaskedSnapshot_missingAnchorUid_returnsSameSnapshot() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A", "B");
    MediaItem itemC = createMediaItem("C");
    AddMediaItemsOperation operation =
        new AddMediaItemsOperation(
            /* insertBeforePeriodUid= */ ItemUid.generateItemUid(), ImmutableList.of(itemC));

    CastPlayerStateSnapshot updatedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);

    assertThat(updatedSnapshot).isSameInstanceAs(initialSnapshot);
  }

  @Test
  public void addMediaItems_createMaskedSnapshot_toEmptySnapshot_createsSnapshotWithItems() {
    MediaItem itemA = createMediaItem("A");
    AddMediaItemsOperation operation =
        new AddMediaItemsOperation(/* insertBeforePeriodUid= */ null, ImmutableList.of(itemA));

    CastPlayerStateSnapshot updatedSnapshot =
        operation.createMaskedSnapshot(CastPlayerStateSnapshot.EMPTY, timelineTracker);

    assertThat(updatedSnapshot.timeline.getWindowCount()).isEqualTo(1);
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 0)).isEqualTo("A");
    assertThat(updatedSnapshot.currentWindowIndex).isEqualTo(0);
    assertThat(updatedSnapshot.maskedPositionMs).isEqualTo(0L);
  }

  @Test
  public void
      addMediaItems_createMaskedSnapshot_toEmptySnapshotWithClipping_masksDefaultPosition() {
    MediaItem clippedItem =
        createMediaItem("A")
            .buildUpon()
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(5_000L).build())
            .build();
    AddMediaItemsOperation operation =
        new AddMediaItemsOperation(
            /* insertBeforePeriodUid= */ null, ImmutableList.of(clippedItem));

    CastPlayerStateSnapshot updatedSnapshot =
        operation.createMaskedSnapshot(CastPlayerStateSnapshot.EMPTY, timelineTracker);

    assertThat(updatedSnapshot.currentWindowIndex).isEqualTo(0);
    assertThat(updatedSnapshot.maskedPositionMs).isEqualTo(5_000L);
  }

  @Test
  public void
      addMediaItems_createMaskedSnapshot_afterRemovingLastItemWithClipping_masksDefaultPosition() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A");
    Object uidA = initialSnapshot.timeline.getWindow(0, new Window()).uid;
    CastPlayerStateSnapshot emptiedSnapshot =
        new RemoveMediaItemsOperation(ImmutableList.of(uidA))
            .createMaskedSnapshot(initialSnapshot, timelineTracker);
    MediaItem clippedItem =
        createMediaItem("B")
            .buildUpon()
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(5_000L).build())
            .build();
    AddMediaItemsOperation addOperation =
        new AddMediaItemsOperation(
            /* insertBeforePeriodUid= */ null, ImmutableList.of(clippedItem));

    CastPlayerStateSnapshot updatedSnapshot =
        addOperation.createMaskedSnapshot(emptiedSnapshot, timelineTracker);

    assertThat(emptiedSnapshot.timeline.isEmpty()).isTrue();
    assertThat(emptiedSnapshot.maskedPositionMs).isEqualTo(0L);
    assertThat(updatedSnapshot.currentWindowIndex).isEqualTo(0);
    assertThat(updatedSnapshot.maskedPositionMs).isEqualTo(5_000L);
  }

  @Test
  public void removeMediaItems_createMaskedSnapshot_singleItem_removesItemAndShiftsWindowIndex() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 2, "A", "B", "C");
    Object uidA = initialSnapshot.timeline.getWindow(0, new Window()).uid;
    Object uidB = initialSnapshot.timeline.getWindow(1, new Window()).uid;
    Object uidC = initialSnapshot.timeline.getWindow(2, new Window()).uid;
    RemoveMediaItemsOperation operation = new RemoveMediaItemsOperation(ImmutableList.of(uidB));

    CastPlayerStateSnapshot updatedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);

    assertThat(updatedSnapshot.timeline.getWindowCount()).isEqualTo(2);
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 0)).isEqualTo("A");
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 1)).isEqualTo("C");
    assertThat(updatedSnapshot.timeline.getWindow(0, new Window()).uid).isEqualTo(uidA);
    assertThat(updatedSnapshot.timeline.getWindow(1, new Window()).uid).isEqualTo(uidC);
    // Playing item "C" shifted from index 2 to index 1.
    assertThat(updatedSnapshot.currentWindowIndex).isEqualTo(1);
  }

  @Test
  public void removeMediaItems_createMaskedSnapshot_range_removesItems() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A", "B", "C", "D");
    Object uidB = initialSnapshot.timeline.getWindow(1, new Window()).uid;
    Object uidC = initialSnapshot.timeline.getWindow(2, new Window()).uid;
    RemoveMediaItemsOperation operation =
        new RemoveMediaItemsOperation(ImmutableList.of(uidB, uidC));

    CastPlayerStateSnapshot updatedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);

    assertThat(updatedSnapshot.timeline.getWindowCount()).isEqualTo(2);
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 0)).isEqualTo("A");
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 1)).isEqualTo("D");
  }

  @Test
  public void removeMediaItems_createMaskedSnapshot_all_returnsEmptySnapshot() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 1, "A", "B");
    Object uidA = initialSnapshot.timeline.getWindow(0, new Window()).uid;
    Object uidB = initialSnapshot.timeline.getWindow(1, new Window()).uid;
    RemoveMediaItemsOperation operation =
        new RemoveMediaItemsOperation(ImmutableList.of(uidA, uidB));

    CastPlayerStateSnapshot updatedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);

    assertThat(updatedSnapshot.timeline.isEmpty()).isTrue();
    assertThat(updatedSnapshot.currentWindowIndex).isEqualTo(0);
    assertThat(updatedSnapshot.maskedPositionMs).isEqualTo(0L);
  }

  @Test
  public void removeMediaItems_createMaskedSnapshot_emptyRange_returnsSameSnapshot() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A", "B");
    RemoveMediaItemsOperation operation = new RemoveMediaItemsOperation(ImmutableList.of());

    CastPlayerStateSnapshot updatedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);

    assertThat(updatedSnapshot).isSameInstanceAs(initialSnapshot);
  }

  @Test
  public void moveMediaItems_createMaskedSnapshot_forward_movesItemsAndTracksPlayingWindow() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A", "B", "C", "D");
    Object uidA = initialSnapshot.timeline.getWindow(0, new Window()).uid;
    Object uidD = initialSnapshot.timeline.getWindow(3, new Window()).uid;
    // Move "A" before "D" -> [B, C, A, D]
    MoveMediaItemsOperation operation =
        new MoveMediaItemsOperation(ImmutableList.of(uidA), /* insertBeforePeriodUid= */ uidD);

    CastPlayerStateSnapshot updatedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);

    assertThat(updatedSnapshot.timeline.getWindowCount()).isEqualTo(4);
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 0)).isEqualTo("B");
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 1)).isEqualTo("C");
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 2)).isEqualTo("A");
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 3)).isEqualTo("D");
    // Playing item "A" moved from index 0 to index 2.
    assertThat(updatedSnapshot.currentWindowIndex).isEqualTo(2);
  }

  @Test
  public void moveMediaItems_createMaskedSnapshot_backward_movesItemsCorrectly() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A", "B", "C", "D");
    Object uidB = initialSnapshot.timeline.getWindow(1, new Window()).uid;
    Object uidD = initialSnapshot.timeline.getWindow(3, new Window()).uid;
    // Move "D" before "B" -> [A, D, B, C]
    MoveMediaItemsOperation operation =
        new MoveMediaItemsOperation(ImmutableList.of(uidD), /* insertBeforePeriodUid= */ uidB);

    CastPlayerStateSnapshot updatedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);

    assertThat(updatedSnapshot.timeline.getWindowCount()).isEqualTo(4);
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 0)).isEqualTo("A");
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 1)).isEqualTo("D");
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 2)).isEqualTo("B");
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 3)).isEqualTo("C");
  }

  @Test
  public void moveMediaItems_createMaskedSnapshot_slice_movesMultipleItems() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A", "B", "C", "D");
    Object uidA = initialSnapshot.timeline.getWindow(0, new Window()).uid;
    Object uidB = initialSnapshot.timeline.getWindow(1, new Window()).uid;
    // Move "A", "B" to end -> [C, D, A, B]
    MoveMediaItemsOperation operation =
        new MoveMediaItemsOperation(
            ImmutableList.of(uidA, uidB), /* insertBeforePeriodUid= */ null);

    CastPlayerStateSnapshot updatedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);

    assertThat(updatedSnapshot.timeline.getWindowCount()).isEqualTo(4);
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 0)).isEqualTo("C");
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 1)).isEqualTo("D");
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 2)).isEqualTo("A");
    assertThat(getMediaIdAt(updatedSnapshot.timeline, 3)).isEqualTo("B");
  }

  @Test
  public void moveMediaItems_createMaskedSnapshot_samePosition_returnsSameSnapshot() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A", "B", "C");
    Object uidB = initialSnapshot.timeline.getWindow(1, new Window()).uid;
    Object uidC = initialSnapshot.timeline.getWindow(2, new Window()).uid;
    MoveMediaItemsOperation operation =
        new MoveMediaItemsOperation(ImmutableList.of(uidB), /* insertBeforePeriodUid= */ uidC);

    CastPlayerStateSnapshot updatedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);

    assertThat(updatedSnapshot).isSameInstanceAs(initialSnapshot);
  }

  @Test
  public void moveMediaItems_createMaskedSnapshot_preservesItemDataAndUids() {
    MediaItem itemA = createMediaItem("A");
    MediaItem itemB = createMediaItem("B");
    ItemUid uidA = ItemUid.generateItemUid();
    ItemUid uidB = ItemUid.generateItemUid();
    Map<ItemUid, ItemData> itemDataMap = new HashMap<>();
    itemDataMap.put(
        uidA,
        new ItemData(
            /* durationUs= */ 100_000_000L,
            /* defaultPositionUs= */ 5_000_000L,
            /* isLive= */ false,
            /* isSeekable= */ true,
            itemA,
            "A"));
    itemDataMap.put(
        uidB,
        new ItemData(
            /* durationUs= */ 200_000_000L,
            /* defaultPositionUs= */ 10_000_000L,
            /* isLive= */ true,
            /* isSeekable= */ true,
            itemB,
            "B"));
    CastTimeline initialTimeline = new CastTimeline(ImmutableList.of(uidA, uidB), itemDataMap);
    CastPlayerStateSnapshot initialSnapshot =
        new CastPlayerStateSnapshot.Builder().setTimeline(initialTimeline).build();
    MoveMediaItemsOperation operation =
        new MoveMediaItemsOperation(ImmutableList.of(uidA), /* insertBeforePeriodUid= */ null);

    CastPlayerStateSnapshot updatedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);

    assertThat(updatedSnapshot.timeline.getWindowCount()).isEqualTo(2);
    Window window0 = updatedSnapshot.timeline.getWindow(0, new Window());
    Window window1 = updatedSnapshot.timeline.getWindow(1, new Window());
    assertThat(window0.uid).isEqualTo(uidB);
    assertThat(window0.durationUs).isEqualTo(200_000_000L);
    assertThat(window0.defaultPositionUs).isEqualTo(10_000_000L);
    assertThat(window0.isLive()).isTrue();
    assertThat(window0.isSeekable).isTrue();
    assertThat(window0.isDynamic).isTrue();

    assertThat(window1.uid).isEqualTo(uidA);
    assertThat(window1.durationUs).isEqualTo(100_000_000L);
    assertThat(window1.defaultPositionUs).isEqualTo(5_000_000L);
    assertThat(window1.isLive()).isFalse();
    assertThat(window1.isSeekable).isTrue();
    assertThat(window1.isDynamic).isFalse();
  }

  @Test
  public void seek_createMaskedSnapshot_updatesWindowIndexAndMaskedPosition() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A", "B", "C");
    Object uidC = initialSnapshot.timeline.getWindow(2, new Window()).uid;
    SeekOperation seekOperation =
        new SeekOperation(
            /* positionMs= */ 45_000L, /* targetPeriodUid= */ uidC, /* isWindowChange= */ true);

    CastPlayerStateSnapshot updatedSnapshot =
        seekOperation.createMaskedSnapshot(initialSnapshot, timelineTracker);

    assertThat(updatedSnapshot.timeline).isSameInstanceAs(initialSnapshot.timeline);
    assertThat(updatedSnapshot.currentWindowIndex).isEqualTo(2);
    assertThat(updatedSnapshot.maskedPositionMs).isEqualTo(45_000L);
  }

  @Test
  public void seek_createMaskedSnapshot_withUnsetPosition_resolvesWindowDefaultPosition() {
    MediaItem itemA = createMediaItem("A");
    MediaItem itemB = createMediaItem("B");
    ItemUid uidA = ItemUid.generateItemUid();
    ItemUid uidB = ItemUid.generateItemUid();
    Map<ItemUid, ItemData> itemDataMap = new HashMap<>();
    itemDataMap.put(
        uidA,
        new ItemData(
            /* durationUs= */ 100_000_000L,
            /* defaultPositionUs= */ 0L,
            /* isLive= */ false,
            /* isSeekable= */ true,
            itemA,
            "A"));
    itemDataMap.put(
        uidB,
        new ItemData(
            /* durationUs= */ 60_000_000L,
            /* defaultPositionUs= */ 60_000_000L,
            /* isLive= */ true,
            /* isSeekable= */ true,
            itemB,
            "B"));
    CastTimeline timeline = new CastTimeline(ImmutableList.of(uidA, uidB), itemDataMap);
    CastPlayerStateSnapshot initialSnapshot =
        new CastPlayerStateSnapshot.Builder()
            .setTimeline(timeline)
            .setMaskedPositionMs(10_000L)
            .build();
    SeekOperation seekOperation =
        new SeekOperation(
            /* positionMs= */ C.TIME_UNSET,
            /* targetPeriodUid= */ uidB,
            /* isWindowChange= */ true);

    CastPlayerStateSnapshot updatedSnapshot =
        seekOperation.createMaskedSnapshot(initialSnapshot, timelineTracker);

    assertThat(updatedSnapshot.currentWindowIndex).isEqualTo(1);
    assertThat(updatedSnapshot.maskedPositionMs).isEqualTo(60_000L);
  }

  @Test
  public void seek_createMaskedSnapshot_reinvokedWithMissingUid_resetsResolvedDefaultPosition() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaStatus mockMediaStatus = mock(MediaStatus.class);
    MediaInfo vodMediaInfo =
        new MediaInfo.Builder("https://example.com/vod.mp4")
            .setContentType(MimeTypes.APPLICATION_MP4)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .build();
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mockMediaStatus);
    when(mockMediaStatus.getMediaInfo()).thenReturn(vodMediaInfo);
    ItemUid uid = ItemUid.of("uid-0");
    CastTimeline timelineWithClippedItem =
        new CastTimeline(
            ImmutableList.of(uid),
            ImmutableMap.of(
                uid,
                new ItemData(
                    /* durationUs= */ 60_000_000L,
                    /* defaultPositionUs= */ 5_000_000L,
                    /* isLive= */ false,
                    /* isSeekable= */ true,
                    createMediaItem("clipped"),
                    "https://example.com/vod.mp4")));
    SeekOperation seekOperation =
        new SeekOperation(
            /* positionMs= */ C.TIME_UNSET,
            /* targetPeriodUid= */ uid,
            /* isWindowChange= */ false);
    CastPlayerStateSnapshot unusedFirstSnapshot =
        seekOperation.createMaskedSnapshot(
            new CastPlayerStateSnapshot.Builder()
                .setTimeline(timelineWithClippedItem)
                .setMaskedPositionMs(0L)
                .build(),
            timelineTracker);

    CastPlayerStateSnapshot secondSnapshot =
        seekOperation.createMaskedSnapshot(
            createSampleSnapshot(/* currentWindowIndex= */ 0, "other"), timelineTracker);
    PendingResult<MediaChannelResult> unusedResult =
        seekOperation.execute(
            mockRemoteMediaClient, timelineTracker, new PlayerTransferState.Builder().build());

    assertThat(secondSnapshot.maskedPositionMs).isEqualTo(C.TIME_UNSET);
    verify(mockRemoteMediaClient)
        .seek(new MediaSeekOptions.Builder().setPosition(0L).setIsSeekToInfinite(false).build());
  }

  @Test
  public void addMediaItems_createMaskedSnapshot_calledTwice_isIdempotent() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A", "B");
    Object uidB = initialSnapshot.timeline.getWindow(1, new Window()).uid;
    MediaItem itemC = createMediaItem("C");
    AddMediaItemsOperation operation =
        new AddMediaItemsOperation(/* insertBeforePeriodUid= */ uidB, ImmutableList.of(itemC));

    CastPlayerStateSnapshot firstMaskedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);
    CastPlayerStateSnapshot secondMaskedSnapshot =
        operation.createMaskedSnapshot(firstMaskedSnapshot, timelineTracker);

    assertThat(secondMaskedSnapshot).isSameInstanceAs(firstMaskedSnapshot);
    assertThat(secondMaskedSnapshot.timeline.getWindowCount()).isEqualTo(3);
  }

  @Test
  public void addMediaItems_createMaskedSnapshot_whenSomeItemsAlreadyPresent_insertsOnlyMissing() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A", "B");
    MediaItem itemC = createMediaItem("C");
    MediaItem itemD = createMediaItem("D");
    AddMediaItemsOperation operation =
        new AddMediaItemsOperation(
            /* insertBeforePeriodUid= */ null, ImmutableList.of(itemC, itemD));

    // First call registers synthetic UIDs for C (index 2) and D (index 3).
    CastPlayerStateSnapshot firstMasked =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);
    Object uidC = firstMasked.timeline.getWindow(2, new Window()).uid;

    // Simulate a partial receiver snapshot where C is already present (for example, [A, B, C])
    // but D is not.
    CastPlayerStateSnapshot partialSnapshot =
        new RemoveMediaItemsOperation(
                ImmutableList.of(firstMasked.timeline.getWindow(3, new Window()).uid))
            .createMaskedSnapshot(firstMasked, timelineTracker);

    CastPlayerStateSnapshot remasked =
        operation.createMaskedSnapshot(partialSnapshot, timelineTracker);

    assertThat(remasked.timeline.getWindowCount()).isEqualTo(4);
    assertThat(remasked.timeline.getWindow(2, new Window()).uid).isEqualTo(uidC);
    assertThat(getMediaIdAt(remasked.timeline, 2)).isEqualTo("C");
    assertThat(getMediaIdAt(remasked.timeline, 3)).isEqualTo("D");
  }

  @Test
  public void removeMediaItems_createMaskedSnapshot_calledTwice_isIdempotent() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 2, "A", "B", "C");
    Object uidB = initialSnapshot.timeline.getWindow(1, new Window()).uid;
    RemoveMediaItemsOperation operation = new RemoveMediaItemsOperation(ImmutableList.of(uidB));

    CastPlayerStateSnapshot firstMaskedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);
    CastPlayerStateSnapshot secondMaskedSnapshot =
        operation.createMaskedSnapshot(firstMaskedSnapshot, timelineTracker);

    assertThat(secondMaskedSnapshot).isSameInstanceAs(firstMaskedSnapshot);
    assertThat(secondMaskedSnapshot.timeline.getWindowCount()).isEqualTo(2);
    assertThat(secondMaskedSnapshot.currentWindowIndex).isEqualTo(1);
  }

  @Test
  public void moveMediaItems_createMaskedSnapshot_calledTwice_isIdempotent() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A", "B", "C", "D");
    Object uidA = initialSnapshot.timeline.getWindow(0, new Window()).uid;
    Object uidD = initialSnapshot.timeline.getWindow(3, new Window()).uid;
    MoveMediaItemsOperation operation =
        new MoveMediaItemsOperation(ImmutableList.of(uidA), /* insertBeforePeriodUid= */ uidD);

    CastPlayerStateSnapshot firstMaskedSnapshot =
        operation.createMaskedSnapshot(initialSnapshot, timelineTracker);
    CastPlayerStateSnapshot secondMaskedSnapshot =
        operation.createMaskedSnapshot(firstMaskedSnapshot, timelineTracker);

    assertThat(secondMaskedSnapshot).isSameInstanceAs(firstMaskedSnapshot);
    assertThat(secondMaskedSnapshot.timeline.getWindowCount()).isEqualTo(4);
    assertThat(getMediaIdAt(secondMaskedSnapshot.timeline, 0)).isEqualTo("B");
    assertThat(getMediaIdAt(secondMaskedSnapshot.timeline, 1)).isEqualTo("C");
    assertThat(getMediaIdAt(secondMaskedSnapshot.timeline, 2)).isEqualTo("A");
    assertThat(getMediaIdAt(secondMaskedSnapshot.timeline, 3)).isEqualTo("D");
    assertThat(secondMaskedSnapshot.currentWindowIndex).isEqualTo(2);
  }

  @Test
  public void setMediaItems_shouldReloadOnQueueEnd_returnsTrue() {
    CastPlayerStateSnapshot baseSnapshot = createSampleSnapshot(/* currentWindowIndex= */ 0, "A");
    SetMediaItemsOperation operation =
        new SetMediaItemsOperation(
            ImmutableList.of(createMediaItem("B")), /* startIndex= */ 0, /* startPositionMs= */ 0L);

    assertThat(operation.shouldReloadOnQueueEnd(baseSnapshot)).isTrue();
  }

  @Test
  public void seek_shouldReloadOnQueueEnd_whenTargetUidPresent_returnsTrue() {
    CastPlayerStateSnapshot baseSnapshot = createSampleSnapshot(/* currentWindowIndex= */ 0, "A");
    Object uidA = baseSnapshot.timeline.getWindow(0, new Window()).uid;
    SeekOperation operation =
        new SeekOperation(
            /* positionMs= */ 0L, /* targetPeriodUid= */ uidA, /* isWindowChange= */ false);

    assertThat(operation.shouldReloadOnQueueEnd(baseSnapshot)).isTrue();
  }

  @Test
  public void seek_shouldReloadOnQueueEnd_whenTargetUidMissing_returnsFalse() {
    CastPlayerStateSnapshot baseSnapshot = createSampleSnapshot(/* currentWindowIndex= */ 0, "A");
    SeekOperation operation =
        new SeekOperation(
            /* positionMs= */ 45_000L,
            /* targetPeriodUid= */ ItemUid.of("missing-uid"),
            /* isWindowChange= */ true);

    assertThat(operation.shouldReloadOnQueueEnd(baseSnapshot)).isFalse();
  }

  @Test
  public void addMediaItems_shouldReloadOnQueueEnd_whenBaseTimelineIsEmpty_returnsTrue() {
    AddMediaItemsOperation operation =
        new AddMediaItemsOperation(
            /* insertBeforePeriodUid= */ null, ImmutableList.of(createMediaItem("A")));

    assertThat(operation.shouldReloadOnQueueEnd(CastPlayerStateSnapshot.EMPTY)).isTrue();
  }

  @Test
  public void addMediaItems_shouldReloadOnQueueEnd_whenBaseTimelineIsNonEmpty_returnsFalse() {
    CastPlayerStateSnapshot baseSnapshot = createSampleSnapshot(/* currentWindowIndex= */ 0, "A");
    AddMediaItemsOperation operation =
        new AddMediaItemsOperation(
            /* insertBeforePeriodUid= */ null, ImmutableList.of(createMediaItem("B")));

    assertThat(operation.shouldReloadOnQueueEnd(baseSnapshot)).isFalse();
  }

  @Test
  public void moveMediaItems_shouldReloadOnQueueEnd_returnsFalse() {
    CastPlayerStateSnapshot baseSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A", "B");
    Object uidA = baseSnapshot.timeline.getWindow(0, new Window()).uid;
    MoveMediaItemsOperation operation =
        new MoveMediaItemsOperation(ImmutableList.of(uidA), /* insertBeforePeriodUid= */ null);

    assertThat(operation.shouldReloadOnQueueEnd(baseSnapshot)).isFalse();
  }

  @Test
  public void removeMediaItems_shouldReloadOnQueueEnd_returnsFalse() {
    CastPlayerStateSnapshot baseSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A", "B");
    Object uidA = baseSnapshot.timeline.getWindow(0, new Window()).uid;
    RemoveMediaItemsOperation operation = new RemoveMediaItemsOperation(ImmutableList.of(uidA));

    assertThat(operation.shouldReloadOnQueueEnd(baseSnapshot)).isFalse();
  }

  @Test
  public void setMediaItems_requiresCompleteTimeline_returnsFalse() {
    SetMediaItemsOperation operation =
        new SetMediaItemsOperation(
            ImmutableList.of(createMediaItem("A")), /* startIndex= */ 0, /* startPositionMs= */ 0L);

    assertThat(operation.requiresCompleteTimeline()).isFalse();
  }

  @Test
  public void seek_requiresCompleteTimeline_sameWindow_returnsFalse() {
    SeekOperation operation =
        new SeekOperation(
            /* positionMs= */ 1_000L,
            /* targetPeriodUid= */ ItemUid.of("uid-0"),
            /* isWindowChange= */ false);

    assertThat(operation.requiresCompleteTimeline()).isFalse();
  }

  @Test
  public void seek_requiresCompleteTimeline_windowChange_returnsTrue() {
    SeekOperation operation =
        new SeekOperation(
            /* positionMs= */ 1_000L,
            /* targetPeriodUid= */ ItemUid.of("uid-1"),
            /* isWindowChange= */ true);

    assertThat(operation.requiresCompleteTimeline()).isTrue();
  }

  @Test
  public void addMediaItems_requiresCompleteTimeline_returnsTrue() {
    AddMediaItemsOperation operation =
        new AddMediaItemsOperation(
            /* insertBeforePeriodUid= */ null, ImmutableList.of(createMediaItem("A")));

    assertThat(operation.requiresCompleteTimeline()).isTrue();
  }

  @Test
  public void moveMediaItems_requiresCompleteTimeline_returnsTrue() {
    MoveMediaItemsOperation operation =
        new MoveMediaItemsOperation(
            ImmutableList.of(ItemUid.of("uid-0")), /* insertBeforePeriodUid= */ null);

    assertThat(operation.requiresCompleteTimeline()).isTrue();
  }

  @Test
  public void removeMediaItems_requiresCompleteTimeline_returnsTrue() {
    RemoveMediaItemsOperation operation =
        new RemoveMediaItemsOperation(ImmutableList.of(ItemUid.of("uid-0")));

    assertThat(operation.requiresCompleteTimeline()).isTrue();
  }

  @Test
  public void executesLoad_nonAddOperations_returnsExpectedDefaults() {
    RemoteMediaClient mockRemoteMediaClient = createMockRemoteMediaClient(/* itemIds...= */ 10, 20);
    SetMediaItemsOperation setOp =
        new SetMediaItemsOperation(
            ImmutableList.of(createMediaItem("B")), /* startIndex= */ 0, /* startPositionMs= */ 0L);
    MoveMediaItemsOperation moveOp =
        new MoveMediaItemsOperation(
            ImmutableList.of(ItemUid.of("uid-0")), /* insertBeforePeriodUid= */ null);
    RemoveMediaItemsOperation removeOp =
        new RemoveMediaItemsOperation(ImmutableList.of(ItemUid.of("uid-0")));
    SeekOperation seekOp =
        new SeekOperation(
            /* positionMs= */ 5_000L,
            /* targetPeriodUid= */ ItemUid.of("uid-1"),
            /* isWindowChange= */ true);
    SetPlayWhenReadyOperation playOp = new SetPlayWhenReadyOperation(/* playWhenReady= */ true);
    SetRepeatModeOperation repeatOp = new SetRepeatModeOperation(Player.REPEAT_MODE_ALL);

    assertThat(setOp.executesLoad(mockRemoteMediaClient)).isTrue();
    assertThat(moveOp.executesLoad(mockRemoteMediaClient)).isFalse();
    assertThat(removeOp.executesLoad(mockRemoteMediaClient)).isFalse();
    assertThat(seekOp.executesLoad(mockRemoteMediaClient)).isFalse();
    assertThat(playOp.executesLoad(mockRemoteMediaClient)).isFalse();
    assertThat(repeatOp.executesLoad(mockRemoteMediaClient)).isFalse();
  }

  @Test
  public void addMediaItems_emptyReceiverQueueOrNullStatus_executesLoadReturnsTrue() {
    RemoteMediaClient emptyQueueClient = createMockRemoteMediaClient();
    RemoteMediaClient nullStatusClient = mock(RemoteMediaClient.class);
    AddMediaItemsOperation operation =
        new AddMediaItemsOperation(
            /* insertBeforePeriodUid= */ null, ImmutableList.of(createMediaItem("B")));

    assertThat(operation.executesLoad(emptyQueueClient)).isTrue();
    assertThat(operation.executesLoad(nullStatusClient)).isTrue();
  }

  @Test
  public void addMediaItems_nonEmptyReceiverQueue_executesLoadReturnsFalse() {
    RemoteMediaClient populatedQueueClient = createMockRemoteMediaClient(/* itemIds...= */ 10);
    AddMediaItemsOperation operation =
        new AddMediaItemsOperation(
            /* insertBeforePeriodUid= */ null, ImmutableList.of(createMediaItem("B")));

    assertThat(operation.executesLoad(populatedQueueClient)).isFalse();
  }

  @Test
  public void setPlayWhenReady_metadataAndMasking_updatesPlayWhenReady() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A");
    SetPlayWhenReadyOperation playOp = new SetPlayWhenReadyOperation(/* playWhenReady= */ true);
    SetPlayWhenReadyOperation pauseOp = new SetPlayWhenReadyOperation(/* playWhenReady= */ false);

    CastPlayerStateSnapshot playingSnapshot =
        playOp.createMaskedSnapshot(initialSnapshot, timelineTracker);
    CastPlayerStateSnapshot pausedSnapshot =
        pauseOp.createMaskedSnapshot(playingSnapshot, timelineTracker);

    assertThat(playOp.isPlaybackStateOperation()).isTrue();
    assertThat(playOp.requiresCompleteTimeline()).isFalse();
    assertThat(playingSnapshot.playWhenReady).isTrue();
    assertThat(playingSnapshot.timeline).isSameInstanceAs(initialSnapshot.timeline);
    assertThat(pausedSnapshot.playWhenReady).isFalse();
  }

  @Test
  public void setPlayWhenReady_canExecute_nullMediaStatus_returnsFalse() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(null);
    SetPlayWhenReadyOperation playOp = new SetPlayWhenReadyOperation(/* playWhenReady= */ true);

    assertThat(playOp.canExecute(timelineTracker, mockRemoteMediaClient)).isFalse();
  }

  @Test
  public void setPlayWhenReady_canExecute_activeMedia_returnsTrue() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mock(MediaStatus.class));
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PAUSED);
    SetPlayWhenReadyOperation playOp = new SetPlayWhenReadyOperation(/* playWhenReady= */ true);

    assertThat(playOp.canExecute(timelineTracker, mockRemoteMediaClient)).isTrue();
  }

  @Test
  public void setPlayWhenReady_canExecute_queueEnded_returnsFalse() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mock(MediaStatus.class));
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_IDLE);
    when(mockRemoteMediaClient.getIdleReason()).thenReturn(MediaStatus.IDLE_REASON_FINISHED);
    SetPlayWhenReadyOperation playOp = new SetPlayWhenReadyOperation(/* playWhenReady= */ true);

    assertThat(playOp.canExecute(timelineTracker, mockRemoteMediaClient)).isFalse();
  }

  @Test
  public void setPlayWhenReady_execute_callsPlayOrPauseOnRemoteMediaClient() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    PlayerTransferState transferState = new PlayerTransferState.Builder().build();
    SetPlayWhenReadyOperation playOp = new SetPlayWhenReadyOperation(/* playWhenReady= */ true);
    SetPlayWhenReadyOperation pauseOp = new SetPlayWhenReadyOperation(/* playWhenReady= */ false);

    PendingResult<MediaChannelResult> unusedPlay =
        playOp.execute(mockRemoteMediaClient, timelineTracker, transferState);
    PendingResult<MediaChannelResult> unusedPause =
        pauseOp.execute(mockRemoteMediaClient, timelineTracker, transferState);

    verify(mockRemoteMediaClient).play();
    verify(mockRemoteMediaClient).pause();
  }

  @Test
  public void setRepeatMode_metadataAndMasking_updatesRepeatMode() {
    CastPlayerStateSnapshot initialSnapshot =
        createSampleSnapshot(/* currentWindowIndex= */ 0, "A");
    SetRepeatModeOperation repeatAllOp = new SetRepeatModeOperation(Player.REPEAT_MODE_ALL);
    SetRepeatModeOperation repeatOffOp = new SetRepeatModeOperation(Player.REPEAT_MODE_OFF);

    CastPlayerStateSnapshot repeatAllSnapshot =
        repeatAllOp.createMaskedSnapshot(initialSnapshot, timelineTracker);
    CastPlayerStateSnapshot repeatOffSnapshot =
        repeatOffOp.createMaskedSnapshot(repeatAllSnapshot, timelineTracker);

    assertThat(repeatAllOp.isPlaybackStateOperation()).isTrue();
    assertThat(repeatAllOp.requiresCompleteTimeline()).isFalse();
    assertThat(repeatAllSnapshot.repeatMode).isEqualTo(Player.REPEAT_MODE_ALL);
    assertThat(repeatAllSnapshot.timeline).isSameInstanceAs(initialSnapshot.timeline);
    assertThat(repeatOffSnapshot.repeatMode).isEqualTo(Player.REPEAT_MODE_OFF);
  }

  @Test
  public void setRepeatMode_canExecute_nullMediaStatus_returnsFalse() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(null);
    SetRepeatModeOperation repeatOp = new SetRepeatModeOperation(Player.REPEAT_MODE_ALL);

    assertThat(repeatOp.canExecute(timelineTracker, mockRemoteMediaClient)).isFalse();
  }

  @Test
  public void setRepeatMode_canExecute_activeMedia_returnsTrue() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mock(MediaStatus.class));
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PAUSED);
    SetRepeatModeOperation repeatOp = new SetRepeatModeOperation(Player.REPEAT_MODE_ALL);

    assertThat(repeatOp.canExecute(timelineTracker, mockRemoteMediaClient)).isTrue();
  }

  @Test
  public void setRepeatMode_canExecute_queueEnded_returnsFalse() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mock(MediaStatus.class));
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_IDLE);
    when(mockRemoteMediaClient.getIdleReason()).thenReturn(MediaStatus.IDLE_REASON_FINISHED);
    SetRepeatModeOperation repeatOp = new SetRepeatModeOperation(Player.REPEAT_MODE_ALL);

    assertThat(repeatOp.canExecute(timelineTracker, mockRemoteMediaClient)).isFalse();
  }

  @Test
  public void setRepeatMode_execute_callsQueueSetRepeatModeOnRemoteMediaClient() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    PlayerTransferState transferState = new PlayerTransferState.Builder().build();
    SetRepeatModeOperation repeatOneOp = new SetRepeatModeOperation(Player.REPEAT_MODE_ONE);
    SetRepeatModeOperation repeatAllOp = new SetRepeatModeOperation(Player.REPEAT_MODE_ALL);
    SetRepeatModeOperation repeatOffOp = new SetRepeatModeOperation(Player.REPEAT_MODE_OFF);

    PendingResult<MediaChannelResult> unusedOne =
        repeatOneOp.execute(mockRemoteMediaClient, timelineTracker, transferState);
    PendingResult<MediaChannelResult> unusedAll =
        repeatAllOp.execute(mockRemoteMediaClient, timelineTracker, transferState);
    PendingResult<MediaChannelResult> unusedOff =
        repeatOffOp.execute(mockRemoteMediaClient, timelineTracker, transferState);

    verify(mockRemoteMediaClient)
        .queueSetRepeatMode(MediaStatus.REPEAT_MODE_REPEAT_SINGLE, /* customData= */ null);
    verify(mockRemoteMediaClient)
        .queueSetRepeatMode(MediaStatus.REPEAT_MODE_REPEAT_ALL, /* customData= */ null);
    verify(mockRemoteMediaClient)
        .queueSetRepeatMode(MediaStatus.REPEAT_MODE_REPEAT_OFF, /* customData= */ null);
  }

  @Test
  @SuppressWarnings("WrongConstant") // Deliberately passing an invalid repeat mode.
  public void setRepeatMode_invalidRepeatMode_throwsIllegalArgumentException() {
    assertThrows(
        IllegalArgumentException.class, () -> new SetRepeatModeOperation(/* repeatMode= */ 99));
  }

  @Test
  public void setMediaItems_getReloadStartPositionMs_returnsStartPosition() {
    SetMediaItemsOperation unsetOperation =
        new SetMediaItemsOperation(
            ImmutableList.of(createMediaItem("A")),
            /* startIndex= */ 0,
            /* startPositionMs= */ C.TIME_UNSET);
    SetMediaItemsOperation explicitOperation =
        new SetMediaItemsOperation(
            ImmutableList.of(createMediaItem("A")),
            /* startIndex= */ 0,
            /* startPositionMs= */ 12_000L);

    assertThat(unsetOperation.getReloadStartPositionMs()).isEqualTo(C.TIME_UNSET);
    assertThat(explicitOperation.getReloadStartPositionMs()).isEqualTo(12_000L);
  }

  @Test
  public void seek_getReloadStartPositionMs_returnsPosition() {
    SeekOperation unsetSeek =
        new SeekOperation(
            /* positionMs= */ C.TIME_UNSET,
            /* targetPeriodUid= */ ItemUid.of("uid-0"),
            /* isWindowChange= */ false);
    SeekOperation explicitSeek =
        new SeekOperation(
            /* positionMs= */ 8_000L,
            /* targetPeriodUid= */ ItemUid.of("uid-0"),
            /* isWindowChange= */ false);

    assertThat(unsetSeek.getReloadStartPositionMs()).isEqualTo(C.TIME_UNSET);
    assertThat(explicitSeek.getReloadStartPositionMs()).isEqualTo(8_000L);
  }

  @Test
  public void addMediaItems_getReloadStartPositionMs_returnsTimeUnset() {
    AddMediaItemsOperation operation =
        new AddMediaItemsOperation(
            /* insertBeforePeriodUid= */ null, ImmutableList.of(createMediaItem("A")));

    assertThat(operation.getReloadStartPositionMs()).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void setMediaItems_execute_withUnsetStartPosition_passesPlayPositionUnassigned() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    SetMediaItemsOperation operation =
        new SetMediaItemsOperation(
            ImmutableList.of(createMediaItem("A"), createMediaItem("B")),
            /* startIndex= */ 1,
            /* startPositionMs= */ C.TIME_UNSET);
    CastPlayerStateSnapshot unusedSnapshot =
        operation.createMaskedSnapshot(CastPlayerStateSnapshot.EMPTY, timelineTracker);

    PendingResult<MediaChannelResult> unusedResult =
        operation.execute(
            mockRemoteMediaClient, timelineTracker, new PlayerTransferState.Builder().build());

    ArgumentCaptor<MediaLoadRequestData> loadCaptor =
        ArgumentCaptor.forClass(MediaLoadRequestData.class);
    verify(mockRemoteMediaClient).load(loadCaptor.capture());
    MediaLoadRequestData requestData = loadCaptor.getValue();
    assertThat(requestData.getQueueData().getStartIndex()).isEqualTo(1);
    assertThat(requestData.getQueueData().getStartTime())
        .isEqualTo(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED);
    assertThat(requestData.getCurrentTime())
        .isEqualTo(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED);
  }

  @Test
  public void addMediaItems_execute_onEmptyReceiverQueue_passesPlayPositionUnassigned() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaQueue mockMediaQueue = mock(MediaQueue.class);
    when(mockRemoteMediaClient.getMediaQueue()).thenReturn(mockMediaQueue);
    when(mockMediaQueue.getItemIds()).thenReturn(new int[0]);
    AddMediaItemsOperation operation =
        new AddMediaItemsOperation(
            /* insertBeforePeriodUid= */ null, ImmutableList.of(createMediaItem("A")));
    CastPlayerStateSnapshot unusedSnapshot =
        operation.createMaskedSnapshot(CastPlayerStateSnapshot.EMPTY, timelineTracker);

    PendingResult<MediaChannelResult> unusedResult =
        operation.execute(
            mockRemoteMediaClient, timelineTracker, new PlayerTransferState.Builder().build());

    ArgumentCaptor<MediaLoadRequestData> loadCaptor =
        ArgumentCaptor.forClass(MediaLoadRequestData.class);
    verify(mockRemoteMediaClient).load(loadCaptor.capture());
    MediaLoadRequestData requestData = loadCaptor.getValue();
    assertThat(requestData.getQueueData().getStartIndex()).isEqualTo(0);
    assertThat(requestData.getQueueData().getStartTime())
        .isEqualTo(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED);
    assertThat(requestData.getCurrentTime())
        .isEqualTo(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED);
  }

  @Test
  public void seek_execute_sameWindowOnLiveStream_addsLiveSeekableRangeStart() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaStatus mockMediaStatus = mock(MediaStatus.class);
    MediaInfo liveMediaInfo =
        new MediaInfo.Builder("https://example.com/live.m3u8")
            .setContentType(MimeTypes.APPLICATION_M3U8)
            .setStreamType(MediaInfo.STREAM_TYPE_LIVE)
            .build();
    MediaLiveSeekableRange seekableRange =
        new MediaLiveSeekableRange.Builder()
            .setStartTime(100_000L)
            .setEndTime(160_000L)
            .setIsMovingWindow(true)
            .setIsLiveDone(false)
            .build();
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mockMediaStatus);
    when(mockMediaStatus.getMediaInfo()).thenReturn(liveMediaInfo);
    when(mockMediaStatus.getLiveSeekableRange()).thenReturn(seekableRange);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeStart()).thenReturn(100_000L);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeEnd()).thenReturn(160_000L);
    SeekOperation seekOperation =
        new SeekOperation(
            /* positionMs= */ 15_000L,
            /* targetPeriodUid= */ ItemUid.of("uid-0"),
            /* isWindowChange= */ false);

    PendingResult<MediaChannelResult> unused =
        seekOperation.execute(
            mockRemoteMediaClient, timelineTracker, new PlayerTransferState.Builder().build());

    verify(mockRemoteMediaClient)
        .seek(
            new MediaSeekOptions.Builder()
                .setPosition(115_000L)
                .setIsSeekToInfinite(false)
                .build());
  }

  @Test
  public void
      seek_execute_sameWindowOnExtrapolatedLiveStreamBehindLiveEdge_setsIsSeekToInfiniteFalse() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaStatus mockMediaStatus = mock(MediaStatus.class);
    MediaInfo liveMediaInfo =
        new MediaInfo.Builder("https://example.com/live.m3u8")
            .setContentType(MimeTypes.APPLICATION_M3U8)
            .setStreamType(MediaInfo.STREAM_TYPE_LIVE)
            .build();
    MediaLiveSeekableRange seekableRange =
        new MediaLiveSeekableRange.Builder()
            .setStartTime(100_000L)
            .setEndTime(160_000L)
            .setIsMovingWindow(true)
            .setIsLiveDone(false)
            .build();
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mockMediaStatus);
    when(mockMediaStatus.getMediaInfo()).thenReturn(liveMediaInfo);
    when(mockMediaStatus.getLiveSeekableRange()).thenReturn(seekableRange);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeStart()).thenReturn(120_000L);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeEnd()).thenReturn(180_000L);
    SeekOperation seekOperation =
        new SeekOperation(
            /* positionMs= */ 45_000L,
            /* targetPeriodUid= */ ItemUid.of("uid-0"),
            /* isWindowChange= */ false);

    PendingResult<MediaChannelResult> unused =
        seekOperation.execute(
            mockRemoteMediaClient, timelineTracker, new PlayerTransferState.Builder().build());

    verify(mockRemoteMediaClient)
        .seek(
            new MediaSeekOptions.Builder()
                .setPosition(165_000L)
                .setIsSeekToInfinite(false)
                .build());
  }

  @Test
  public void seek_execute_sameWindowOnLiveStreamAtLiveEdge_setsIsSeekToInfiniteTrue() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaStatus mockMediaStatus = mock(MediaStatus.class);
    MediaInfo liveMediaInfo =
        new MediaInfo.Builder("https://example.com/live.m3u8")
            .setContentType(MimeTypes.APPLICATION_M3U8)
            .setStreamType(MediaInfo.STREAM_TYPE_LIVE)
            .build();
    MediaLiveSeekableRange seekableRange =
        new MediaLiveSeekableRange.Builder()
            .setStartTime(100_000L)
            .setEndTime(160_000L)
            .setIsMovingWindow(true)
            .setIsLiveDone(false)
            .build();
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mockMediaStatus);
    when(mockMediaStatus.getMediaInfo()).thenReturn(liveMediaInfo);
    when(mockMediaStatus.getLiveSeekableRange()).thenReturn(seekableRange);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeStart()).thenReturn(100_000L);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeEnd()).thenReturn(160_000L);
    SeekOperation seekOperation =
        new SeekOperation(
            /* positionMs= */ 60_000L,
            /* targetPeriodUid= */ ItemUid.of("uid-0"),
            /* isWindowChange= */ false);

    PendingResult<MediaChannelResult> unused =
        seekOperation.execute(
            mockRemoteMediaClient, timelineTracker, new PlayerTransferState.Builder().build());

    verify(mockRemoteMediaClient)
        .seek(
            new MediaSeekOptions.Builder().setPosition(160_000L).setIsSeekToInfinite(true).build());
  }

  @Test
  public void seek_execute_sameWindowOnLiveStreamBeyondLiveEdge_setsIsSeekToInfiniteTrue() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaStatus mockMediaStatus = mock(MediaStatus.class);
    MediaInfo liveMediaInfo =
        new MediaInfo.Builder("https://example.com/live.m3u8")
            .setContentType(MimeTypes.APPLICATION_M3U8)
            .setStreamType(MediaInfo.STREAM_TYPE_LIVE)
            .build();
    MediaLiveSeekableRange seekableRange =
        new MediaLiveSeekableRange.Builder()
            .setStartTime(100_000L)
            .setEndTime(160_000L)
            .setIsMovingWindow(true)
            .setIsLiveDone(false)
            .build();
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mockMediaStatus);
    when(mockMediaStatus.getMediaInfo()).thenReturn(liveMediaInfo);
    when(mockMediaStatus.getLiveSeekableRange()).thenReturn(seekableRange);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeStart()).thenReturn(100_000L);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeEnd()).thenReturn(160_000L);
    SeekOperation seekOperation =
        new SeekOperation(
            /* positionMs= */ 70_000L,
            /* targetPeriodUid= */ ItemUid.of("uid-0"),
            /* isWindowChange= */ false);

    PendingResult<MediaChannelResult> unused =
        seekOperation.execute(
            mockRemoteMediaClient, timelineTracker, new PlayerTransferState.Builder().build());

    verify(mockRemoteMediaClient)
        .seek(
            new MediaSeekOptions.Builder().setPosition(170_000L).setIsSeekToInfinite(true).build());
  }

  @Test
  public void seek_execute_sameWindowOnLiveStreamWithUnsetPosition_seeksToLiveEdgeWithInfinite() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaStatus mockMediaStatus = mock(MediaStatus.class);
    MediaInfo liveMediaInfo =
        new MediaInfo.Builder("https://example.com/live.m3u8")
            .setContentType(MimeTypes.APPLICATION_M3U8)
            .setStreamType(MediaInfo.STREAM_TYPE_LIVE)
            .build();
    MediaLiveSeekableRange seekableRange =
        new MediaLiveSeekableRange.Builder()
            .setStartTime(100_000L)
            .setEndTime(160_000L)
            .setIsMovingWindow(true)
            .setIsLiveDone(false)
            .build();
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mockMediaStatus);
    when(mockMediaStatus.getMediaInfo()).thenReturn(liveMediaInfo);
    when(mockMediaStatus.getLiveSeekableRange()).thenReturn(seekableRange);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeStart()).thenReturn(100_000L);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeEnd()).thenReturn(160_000L);
    ItemUid uid = ItemUid.of("uid-0");
    CastTimeline timeline =
        new CastTimeline(
            ImmutableList.of(uid),
            ImmutableMap.of(
                uid,
                new ItemData(
                    /* durationUs= */ 60_000_000L,
                    /* defaultPositionUs= */ 60_000_000L,
                    /* isLive= */ true,
                    /* isSeekable= */ true,
                    createMediaItem("live"),
                    "https://example.com/live.m3u8")));
    SeekOperation seekOperation =
        new SeekOperation(
            /* positionMs= */ C.TIME_UNSET,
            /* targetPeriodUid= */ uid,
            /* isWindowChange= */ false);
    CastPlayerStateSnapshot unusedSnapshot =
        seekOperation.createMaskedSnapshot(
            new CastPlayerStateSnapshot.Builder()
                .setTimeline(timeline)
                .setMaskedPositionMs(0L)
                .build(),
            timelineTracker);

    PendingResult<MediaChannelResult> unused =
        seekOperation.execute(
            mockRemoteMediaClient, timelineTracker, new PlayerTransferState.Builder().build());

    verify(mockRemoteMediaClient)
        .seek(
            new MediaSeekOptions.Builder().setPosition(160_000L).setIsSeekToInfinite(true).build());
  }

  @Test
  public void seek_execute_sameWindowOnEndedLiveStreamAtEnd_setsIsSeekToInfiniteFalse() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaStatus mockMediaStatus = mock(MediaStatus.class);
    MediaInfo liveMediaInfo =
        new MediaInfo.Builder("https://example.com/live.m3u8")
            .setContentType(MimeTypes.APPLICATION_M3U8)
            .setStreamType(MediaInfo.STREAM_TYPE_LIVE)
            .build();
    MediaLiveSeekableRange seekableRange =
        new MediaLiveSeekableRange.Builder()
            .setStartTime(100_000L)
            .setEndTime(160_000L)
            .setIsMovingWindow(true)
            .setIsLiveDone(true)
            .build();
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mockMediaStatus);
    when(mockMediaStatus.getMediaInfo()).thenReturn(liveMediaInfo);
    when(mockMediaStatus.getLiveSeekableRange()).thenReturn(seekableRange);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeStart()).thenReturn(100_000L);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeEnd()).thenReturn(160_000L);
    SeekOperation seekOperation =
        new SeekOperation(
            /* positionMs= */ 60_000L,
            /* targetPeriodUid= */ ItemUid.of("uid-0"),
            /* isWindowChange= */ false);

    PendingResult<MediaChannelResult> unused =
        seekOperation.execute(
            mockRemoteMediaClient, timelineTracker, new PlayerTransferState.Builder().build());

    verify(mockRemoteMediaClient)
        .seek(
            new MediaSeekOptions.Builder()
                .setPosition(160_000L)
                .setIsSeekToInfinite(false)
                .build());
  }

  @Test
  public void seek_execute_otherWindowWhileLiveStreamActive_doesNotAddLiveSeekableRangeStart() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaQueue mockMediaQueue = mock(MediaQueue.class);
    MediaStatus mockMediaStatus = mock(MediaStatus.class);
    CastTimelineTracker.RegisteredMediaItems registeredItems =
        timelineTracker.registerMediaItems(
            ImmutableList.of(createMediaItem("live"), createMediaItem("vod")));
    MediaInfo liveMediaInfo =
        new MediaInfo.Builder(registeredItems.queueItems[0].getMedia().getContentId())
            .setContentType(MimeTypes.APPLICATION_M3U8)
            .setStreamType(MediaInfo.STREAM_TYPE_LIVE)
            .setCustomData(registeredItems.queueItems[0].getMedia().getCustomData())
            .build();
    MediaQueueItem liveQueueItem = new MediaQueueItem.Builder(liveMediaInfo).setItemId(10).build();
    MediaQueueItem vodQueueItem =
        new MediaQueueItem.Builder(registeredItems.queueItems[1].getMedia()).setItemId(20).build();
    MediaLiveSeekableRange seekableRange =
        new MediaLiveSeekableRange.Builder()
            .setStartTime(100_000L)
            .setEndTime(160_000L)
            .setIsMovingWindow(true)
            .setIsLiveDone(false)
            .build();
    when(mockRemoteMediaClient.getMediaQueue()).thenReturn(mockMediaQueue);
    when(mockMediaQueue.getItemIds()).thenReturn(new int[] {10, 20});
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mockMediaStatus);
    when(mockMediaStatus.getCurrentItemId()).thenReturn(10);
    when(mockMediaStatus.getMediaInfo()).thenReturn(liveMediaInfo);
    when(mockMediaStatus.getQueueItems()).thenReturn(ImmutableList.of(liveQueueItem, vodQueueItem));
    when(mockMediaStatus.getLiveSeekableRange()).thenReturn(seekableRange);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeStart()).thenReturn(100_000L);
    CastTimeline unusedTimeline = timelineTracker.getCastTimeline(mockRemoteMediaClient);
    SeekOperation seekOperation =
        new SeekOperation(
            /* positionMs= */ 15_000L,
            /* targetPeriodUid= */ registeredItems.itemUids.get(1),
            /* isWindowChange= */ true);

    PendingResult<MediaChannelResult> unused =
        seekOperation.execute(
            mockRemoteMediaClient, timelineTracker, new PlayerTransferState.Builder().build());

    verify(mockRemoteMediaClient)
        .queueJumpToItem(/* itemId= */ 20, /* playPosition= */ 15_000L, /* customData= */ null);
  }

  @Test
  public void seek_execute_otherWindowWithUnsetPosition_passesPlayPositionUnassigned() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaQueue mockMediaQueue = mock(MediaQueue.class);
    MediaStatus mockMediaStatus = mock(MediaStatus.class);
    CastTimelineTracker.RegisteredMediaItems registeredItems =
        timelineTracker.registerMediaItems(
            ImmutableList.of(createMediaItem("live1"), createMediaItem("live2")));
    MediaQueueItem queueItem1 =
        new MediaQueueItem.Builder(registeredItems.queueItems[0].getMedia()).setItemId(10).build();
    MediaQueueItem queueItem2 =
        new MediaQueueItem.Builder(registeredItems.queueItems[1].getMedia()).setItemId(20).build();
    when(mockRemoteMediaClient.getMediaQueue()).thenReturn(mockMediaQueue);
    when(mockMediaQueue.getItemIds()).thenReturn(new int[] {10, 20});
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mockMediaStatus);
    when(mockMediaStatus.getCurrentItemId()).thenReturn(10);
    when(mockMediaStatus.getMediaInfo()).thenReturn(queueItem1.getMedia());
    when(mockMediaStatus.getQueueItems()).thenReturn(ImmutableList.of(queueItem1, queueItem2));
    CastTimeline unusedTimeline = timelineTracker.getCastTimeline(mockRemoteMediaClient);
    SeekOperation seekOperation =
        new SeekOperation(
            /* positionMs= */ C.TIME_UNSET,
            /* targetPeriodUid= */ registeredItems.itemUids.get(1),
            /* isWindowChange= */ true);

    PendingResult<MediaChannelResult> unused =
        seekOperation.execute(
            mockRemoteMediaClient, timelineTracker, new PlayerTransferState.Builder().build());

    verify(mockRemoteMediaClient)
        .queueJumpToItem(
            /* itemId= */ 20,
            /* playPosition= */ MediaLoadRequestData.PLAY_POSITION_UNASSIGNED,
            /* customData= */ null);
  }

  @Test
  public void seek_execute_sameWindowOnVodStream_doesNotAddLiveSeekableRangeStart() {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaStatus mockMediaStatus = mock(MediaStatus.class);
    MediaInfo vodMediaInfo =
        new MediaInfo.Builder("https://example.com/vod.mp4")
            .setContentType(MimeTypes.APPLICATION_MP4)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .build();
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mockMediaStatus);
    when(mockMediaStatus.getMediaInfo()).thenReturn(vodMediaInfo);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeStart()).thenReturn(100_000L);
    SeekOperation seekOperation =
        new SeekOperation(
            /* positionMs= */ 15_000L,
            /* targetPeriodUid= */ ItemUid.of("uid-0"),
            /* isWindowChange= */ false);

    PendingResult<MediaChannelResult> unused =
        seekOperation.execute(
            mockRemoteMediaClient, timelineTracker, new PlayerTransferState.Builder().build());

    verify(mockRemoteMediaClient)
        .seek(
            new MediaSeekOptions.Builder().setPosition(15_000L).setIsSeekToInfinite(false).build());
  }

  private static RemoteMediaClient createMockRemoteMediaClient(int... itemIds) {
    RemoteMediaClient mockRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaStatus mockMediaStatus = mock(MediaStatus.class);
    MediaQueue mockMediaQueue = mock(MediaQueue.class);
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mockMediaStatus);
    when(mockRemoteMediaClient.getMediaQueue()).thenReturn(mockMediaQueue);
    when(mockMediaQueue.getItemIds()).thenReturn(itemIds);
    return mockRemoteMediaClient;
  }

  private CastPlayerStateSnapshot createSampleSnapshot(int currentWindowIndex, String... mediaIds) {
    ImmutableList.Builder<MediaItem> items = ImmutableList.builder();
    for (String id : mediaIds) {
      items.add(createMediaItem(id));
    }
    SetMediaItemsOperation setOp =
        new SetMediaItemsOperation(
            items.build(), currentWindowIndex, /* startPositionMs= */ C.TIME_UNSET);
    return setOp.createMaskedSnapshot(CastPlayerStateSnapshot.EMPTY, timelineTracker);
  }

  private static MediaItem createMediaItem(String id) {
    return new MediaItem.Builder()
        .setMediaId(id)
        .setUri("http://example.com/" + id)
        .setMimeType(MimeTypes.APPLICATION_MP4)
        .build();
  }

  private static String getMediaIdAt(Timeline timeline, int windowIndex) {
    return timeline.getWindow(windowIndex, new Window()).mediaItem.mediaId;
  }
}
