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
package androidx.media3.exoplayer.source;

import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.source.MediaSource.MediaSourceCaller;
import androidx.media3.exoplayer.upstream.BandwidthMeter;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.FakeTimeline.TimelineWindowDefinition;
import androidx.media3.test.utils.TestExoPlayerBuilder;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link BaseMediaSource}. */
@RunWith(AndroidJUnit4.class)
public final class BaseMediaSourceTest {

  @Test
  public void prepareSource_secondCallerAfterUpdateMediaItem_emitsUpdatedItem() {
    FakeMediaSource mediaSource = new FakeMediaSource();
    mediaSource.setCanUpdateMediaItems(true);
    MediaSourceCaller caller1 = (source, timeline) -> {};
    mediaSource.prepareSource(caller1, PlayerId.UNSET, BandwidthMeter.NO_OP);
    MediaItem updatedItem1 = FakeMediaSource.FAKE_MEDIA_ITEM.buildUpon().setTag("updated1").build();
    MediaItem updatedItem2 = FakeMediaSource.FAKE_MEDIA_ITEM.buildUpon().setTag("updated2").build();

    mediaSource.updateMediaItem(updatedItem1);
    mediaSource.updateMediaItem(updatedItem2);
    AtomicReference<Timeline> caller2TimelineRef = new AtomicReference<>();
    MediaSourceCaller caller2 = (source, timeline) -> caller2TimelineRef.set(timeline);
    mediaSource.prepareSource(caller2, PlayerId.UNSET, BandwidthMeter.NO_OP);

    Timeline.Window window =
        checkNotNull(caller2TimelineRef.get())
            .getWindow(/* windowIndex= */ 0, new Timeline.Window());
    assertThat(window.mediaItem).isEqualTo(updatedItem2);
    mediaSource.releaseSource(caller1);
    mediaSource.releaseSource(caller2);
  }

  @Test
  public void prepareSource_secondCallerAfterUpdateAndRefresh_emitsRefreshedItem() {
    FakeMediaSource mediaSource = new FakeMediaSource();
    mediaSource.setCanUpdateMediaItems(true);
    MediaSourceCaller caller1 = (source, timeline) -> {};
    mediaSource.prepareSource(caller1, PlayerId.UNSET, BandwidthMeter.NO_OP);
    MediaItem staleItem = FakeMediaSource.FAKE_MEDIA_ITEM.buildUpon().setTag("stale").build();
    MediaItem freshItem = FakeMediaSource.FAKE_MEDIA_ITEM.buildUpon().setTag("fresh").build();
    Timeline freshTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setMediaItem(freshItem).build());

    mediaSource.updateMediaItem(staleItem);
    mediaSource.setNewSourceInfo(freshTimeline);
    shadowOf(Looper.getMainLooper()).idle();
    AtomicReference<Timeline> caller2TimelineRef = new AtomicReference<>();
    MediaSourceCaller caller2 = (source, timeline) -> caller2TimelineRef.set(timeline);
    mediaSource.prepareSource(caller2, PlayerId.UNSET, BandwidthMeter.NO_OP);

    Timeline.Window window =
        checkNotNull(caller2TimelineRef.get())
            .getWindow(/* windowIndex= */ 0, new Timeline.Window());
    assertThat(window.mediaItem).isEqualTo(freshItem);
    mediaSource.releaseSource(caller1);
    mediaSource.releaseSource(caller2);
  }

  @Test
  public void prepareSource_afterReleaseAndReprepare_doesNotRetainUpdatedItem() {
    FakeMediaSource mediaSource = new FakeMediaSource();
    mediaSource.setCanUpdateMediaItems(true);
    MediaSourceCaller caller1 = (source, timeline) -> {};
    mediaSource.prepareSource(caller1, PlayerId.UNSET, BandwidthMeter.NO_OP);
    MediaItem staleItem = FakeMediaSource.FAKE_MEDIA_ITEM.buildUpon().setTag("stale").build();
    MediaItem freshItem = FakeMediaSource.FAKE_MEDIA_ITEM.buildUpon().setTag("fresh").build();
    Timeline freshTimeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setMediaItem(freshItem).build());

    mediaSource.updateMediaItem(staleItem);
    mediaSource.releaseSource(caller1);
    mediaSource.setNewSourceInfo(freshTimeline);
    MediaSourceCaller caller2 = (source, timeline) -> {};
    mediaSource.prepareSource(caller2, PlayerId.UNSET, BandwidthMeter.NO_OP);
    AtomicReference<Timeline> caller3TimelineRef = new AtomicReference<>();
    MediaSourceCaller caller3 = (source, timeline) -> caller3TimelineRef.set(timeline);
    mediaSource.prepareSource(caller3, PlayerId.UNSET, BandwidthMeter.NO_OP);

    Timeline.Window window =
        checkNotNull(caller3TimelineRef.get())
            .getWindow(/* windowIndex= */ 0, new Timeline.Window());
    assertThat(window.mediaItem).isEqualTo(freshItem);
    mediaSource.releaseSource(caller2);
    mediaSource.releaseSource(caller3);
  }

  @Test
  public void replaceMediaItems_sharedSourceWithLazyPreparation_preservesUpdatedItem()
      throws Exception {
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setUseLazyPreparation(/* useLazyPreparation= */ true)
            .build();
    SilenceMediaSource mediaSource = new SilenceMediaSource(10 * 60 * C.MICROS_PER_SECOND);
    player.setMediaSources(ImmutableList.of(mediaSource, mediaSource));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    Timeline.Window window = new Timeline.Window();
    assertThat(player.getCurrentTimeline().getWindow(/* windowIndex= */ 1, window).isPlaceholder)
        .isTrue();
    MediaItem updatedItem = mediaSource.getMediaItem().buildUpon().setTag("updated").build();

    player.replaceMediaItems(
        /* fromIndex= */ 0, /* toIndex= */ 2, ImmutableList.of(updatedItem, updatedItem));
    player.seekToDefaultPosition(/* mediaItemIndex= */ 1);
    advance(player).untilState(Player.STATE_READY);

    player.getCurrentTimeline().getWindow(/* windowIndex= */ 1, window);
    assertThat(window.isPlaceholder).isFalse();
    assertThat(player.getCurrentMediaItem()).isEqualTo(updatedItem);
    assertThat(window.mediaItem).isEqualTo(updatedItem);
    player.release();
  }
}
