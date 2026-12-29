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
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import androidx.media3.cast.CastTimeline.ItemData;
import androidx.media3.cast.CastTimeline.ItemUid;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link CastPlayerStateSnapshot}. */
@RunWith(AndroidJUnit4.class)
public final class CastPlayerStateSnapshotTest {

  @Test
  public void builder_default_createsEmptySnapshot() {
    CastPlayerStateSnapshot defaultSnapshot = new CastPlayerStateSnapshot.Builder().build();

    assertThat(defaultSnapshot).isEqualTo(CastPlayerStateSnapshot.EMPTY);
    assertThat(defaultSnapshot.timeline).isEqualTo(CastTimeline.EMPTY_CAST_TIMELINE);
    assertThat(defaultSnapshot.currentWindowIndex).isEqualTo(0);
    assertThat(defaultSnapshot.maskedPositionMs).isEqualTo(C.TIME_UNSET);
    assertThat(defaultSnapshot.playWhenReady).isFalse();
    assertThat(defaultSnapshot.repeatMode).isEqualTo(Player.REPEAT_MODE_OFF);
  }

  @Test
  public void buildUpon_preservesAndUpdatesFields() {
    CastTimeline timeline = createTimeline("A", "B");
    CastPlayerStateSnapshot original =
        new CastPlayerStateSnapshot.Builder()
            .setTimeline(timeline)
            .setCurrentWindowIndex(1)
            .setMaskedPositionMs(5_000L)
            .setPlayWhenReady(true)
            .setRepeatMode(Player.REPEAT_MODE_ALL)
            .build();

    CastPlayerStateSnapshot updated = original.buildUpon().setMaskedPositionMs(10_000L).build();

    assertThat(updated.timeline).isEqualTo(timeline);
    assertThat(updated.currentWindowIndex).isEqualTo(1);
    assertThat(updated.maskedPositionMs).isEqualTo(10_000L);
    assertThat(updated.playWhenReady).isTrue();
    assertThat(updated.repeatMode).isEqualTo(Player.REPEAT_MODE_ALL);
    assertThat(original.maskedPositionMs).isEqualTo(5_000L);
  }

  @Test
  public void builder_negativeWindowIndex_throwsIllegalArgumentException() {
    CastPlayerStateSnapshot.Builder builder = new CastPlayerStateSnapshot.Builder();

    assertThrows(IllegalArgumentException.class, () -> builder.setCurrentWindowIndex(-1));
  }

  @Test
  public void builder_outOfBoundsWindowIndex_throwsIllegalStateException() {
    CastTimeline twoItemTimeline = createTimeline("A", "B");
    CastTimeline oneItemTimeline = createTimeline("C");
    CastPlayerStateSnapshot snapshotAtSecondWindow =
        new CastPlayerStateSnapshot.Builder()
            .setTimeline(twoItemTimeline)
            .setCurrentWindowIndex(1)
            .build();
    CastPlayerStateSnapshot.Builder emptyTimelineWithNonZeroIndex =
        new CastPlayerStateSnapshot.Builder().setCurrentWindowIndex(1);
    CastPlayerStateSnapshot.Builder shorterTimeline =
        snapshotAtSecondWindow.buildUpon().setTimeline(oneItemTimeline);
    CastPlayerStateSnapshot.Builder emptiedTimeline =
        snapshotAtSecondWindow.buildUpon().setTimeline(CastTimeline.EMPTY_CAST_TIMELINE);

    assertThrows(IllegalStateException.class, emptyTimelineWithNonZeroIndex::build);
    assertThrows(IllegalStateException.class, shorterTimeline::build);
    assertThrows(IllegalStateException.class, emptiedTimeline::build);
  }

  @Test
  public void equalsAndHashCode_comparesAllFields() {
    CastTimeline timeline1 = createTimeline("A", "B");
    CastTimeline timeline2 = createTimeline("C", "D");
    CastPlayerStateSnapshot base =
        new CastPlayerStateSnapshot.Builder()
            .setTimeline(timeline1)
            .setCurrentWindowIndex(1)
            .setMaskedPositionMs(5_000L)
            .setPlayWhenReady(true)
            .setRepeatMode(Player.REPEAT_MODE_ALL)
            .build();
    CastPlayerStateSnapshot copy = base.buildUpon().build();
    CastPlayerStateSnapshot differentTimeline = base.buildUpon().setTimeline(timeline2).build();
    CastPlayerStateSnapshot differentWindow = base.buildUpon().setCurrentWindowIndex(0).build();
    CastPlayerStateSnapshot differentPosition =
        base.buildUpon().setMaskedPositionMs(9_000L).build();
    CastPlayerStateSnapshot differentPlayWhenReady =
        base.buildUpon().setPlayWhenReady(false).build();
    CastPlayerStateSnapshot differentRepeatMode =
        base.buildUpon().setRepeatMode(Player.REPEAT_MODE_ONE).build();

    assertThat(base).isEqualTo(copy);
    assertThat(base.hashCode()).isEqualTo(copy.hashCode());
    assertThat(base).isNotEqualTo(differentTimeline);
    assertThat(base).isNotEqualTo(differentWindow);
    assertThat(base).isNotEqualTo(differentPosition);
    assertThat(base).isNotEqualTo(differentPlayWhenReady);
    assertThat(base).isNotEqualTo(differentRepeatMode);
  }

  private static CastTimeline createTimeline(String... mediaIds) {
    ImmutableList.Builder<ItemUid> uids = ImmutableList.builder();
    ImmutableMap.Builder<ItemUid, ItemData> itemDataMap = ImmutableMap.builder();
    for (String mediaId : mediaIds) {
      ItemUid uid = ItemUid.of(mediaId);
      uids.add(uid);
      itemDataMap.put(
          uid,
          new ItemData(
              /* durationUs= */ C.TIME_UNSET,
              /* defaultPositionUs= */ C.TIME_UNSET,
              /* isLive= */ false,
              /* isSeekable= */ true,
              MediaItem.fromUri("http://example.com/" + mediaId),
              UNKNOWN_CONTENT_ID));
    }
    return new CastTimeline(uids.build(), itemDataMap.buildOrThrow());
  }
}
