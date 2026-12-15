/*
 * Copyright (C) 2017 The Android Open Source Project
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
package androidx.media3.common;

import static androidx.media3.test.utils.FakeMultiPeriodLiveTimeline.AD_PERIOD_DURATION_MS;
import static androidx.media3.test.utils.FakeMultiPeriodLiveTimeline.PERIOD_DURATION_MS;
import static com.google.common.truth.Truth.assertThat;

import android.os.Bundle;
import androidx.media3.common.MediaItem.LiveConfiguration;
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder;
import androidx.media3.test.utils.FakeMultiPeriodLiveTimeline;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.FakeTimeline.TimelineWindowDefinition;
import androidx.media3.test.utils.TimelineAsserts;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import org.jspecify.annotations.Nullable;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit test for {@link Timeline}. */
@RunWith(AndroidJUnit4.class)
public class TimelineTest {

  @Test
  public void emptyTimeline() {
    TimelineAsserts.assertEmpty(Timeline.EMPTY);
  }

  @Test
  public void singlePeriodTimeline() {
    Timeline timeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setUid(111).build());
    TimelineAsserts.assertWindowTags(timeline, 111);
    TimelineAsserts.assertPeriodCounts(timeline, 1);
    TimelineAsserts.assertPreviousWindowIndices(
        timeline, Player.REPEAT_MODE_OFF, false, C.INDEX_UNSET);
    TimelineAsserts.assertPreviousWindowIndices(timeline, Player.REPEAT_MODE_ONE, false, 0);
    TimelineAsserts.assertPreviousWindowIndices(timeline, Player.REPEAT_MODE_ALL, false, 0);
    TimelineAsserts.assertNextWindowIndices(timeline, Player.REPEAT_MODE_OFF, false, C.INDEX_UNSET);
    TimelineAsserts.assertNextWindowIndices(timeline, Player.REPEAT_MODE_ONE, false, 0);
    TimelineAsserts.assertNextWindowIndices(timeline, Player.REPEAT_MODE_ALL, false, 0);
  }

  @Test
  public void multiPeriodTimeline() {
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder().setPeriodCount(5).setUid(111).build());
    TimelineAsserts.assertWindowTags(timeline, 111);
    TimelineAsserts.assertPeriodCounts(timeline, 5);
    TimelineAsserts.assertPreviousWindowIndices(
        timeline, Player.REPEAT_MODE_OFF, false, C.INDEX_UNSET);
    TimelineAsserts.assertPreviousWindowIndices(timeline, Player.REPEAT_MODE_ONE, false, 0);
    TimelineAsserts.assertPreviousWindowIndices(timeline, Player.REPEAT_MODE_ALL, false, 0);
    TimelineAsserts.assertNextWindowIndices(timeline, Player.REPEAT_MODE_OFF, false, C.INDEX_UNSET);
    TimelineAsserts.assertNextWindowIndices(timeline, Player.REPEAT_MODE_ONE, false, 0);
    TimelineAsserts.assertNextWindowIndices(timeline, Player.REPEAT_MODE_ALL, false, 0);
  }

  @Test
  public void timelineEquals() {
    ImmutableList<TimelineWindowDefinition> timelineWindowDefinitions =
        ImmutableList.of(
            new TimelineWindowDefinition.Builder().setUid(111).build(),
            new TimelineWindowDefinition.Builder().setPeriodCount(2).setUid(222).build(),
            new TimelineWindowDefinition.Builder().setPeriodCount(3).setUid(333).build());
    Timeline timeline1 =
        new FakeTimeline(timelineWindowDefinitions.toArray(new TimelineWindowDefinition[0]));
    Timeline timeline2 =
        new FakeTimeline(timelineWindowDefinitions.toArray(new TimelineWindowDefinition[0]));

    assertThat(timeline1).isEqualTo(timeline2);
    assertThat(timeline1.hashCode()).isEqualTo(timeline2.hashCode());
  }

  @Test
  public void timelineEquals_includesShuffleOrder() {
    ImmutableList<TimelineWindowDefinition> timelineWindowDefinitions =
        ImmutableList.of(
            new TimelineWindowDefinition.Builder().setUid(111).build(),
            new TimelineWindowDefinition.Builder().setPeriodCount(2).setUid(222).build(),
            new TimelineWindowDefinition.Builder().setPeriodCount(3).setUid(333).build());
    Timeline timeline =
        new FakeTimeline(
            new Object[0],
            new DefaultShuffleOrder(timelineWindowDefinitions.size(), /* randomSeed= */ 5),
            timelineWindowDefinitions.toArray(new TimelineWindowDefinition[0]));
    Timeline timelineWithEquivalentShuffleOrder =
        new FakeTimeline(
            new Object[0],
            new DefaultShuffleOrder(timelineWindowDefinitions.size(), /* randomSeed= */ 5),
            timelineWindowDefinitions.toArray(new TimelineWindowDefinition[0]));
    Timeline timelineWithDifferentShuffleOrder =
        new FakeTimeline(
            new Object[0],
            new DefaultShuffleOrder(timelineWindowDefinitions.size(), /* randomSeed= */ 3),
            timelineWindowDefinitions.toArray(new TimelineWindowDefinition[0]));

    assertThat(timeline).isEqualTo(timelineWithEquivalentShuffleOrder);
    assertThat(timeline.hashCode()).isEqualTo(timelineWithEquivalentShuffleOrder.hashCode());
    assertThat(timeline).isNotEqualTo(timelineWithDifferentShuffleOrder);
  }

  @Test
  public void windowEquals() {
    MediaItem mediaItem = new MediaItem.Builder().setUri("uri").setTag(new Object()).build();
    Timeline.Window window = new Timeline.Window();
    assertThat(window).isEqualTo(new Timeline.Window());

    Timeline.Window otherWindow = new Timeline.Window();
    otherWindow.mediaItem = mediaItem;
    assertThat(window).isNotEqualTo(otherWindow);

    otherWindow = new Timeline.Window();
    otherWindow.manifest = new Object();
    assertThat(window).isNotEqualTo(otherWindow);

    otherWindow = new Timeline.Window();
    otherWindow.presentationStartTimeMs = C.TIME_UNSET;
    assertThat(window).isNotEqualTo(otherWindow);

    otherWindow = new Timeline.Window();
    otherWindow.windowStartTimeMs = C.TIME_UNSET;
    assertThat(window).isNotEqualTo(otherWindow);

    otherWindow = new Timeline.Window();
    otherWindow.isSeekable = true;
    assertThat(window).isNotEqualTo(otherWindow);

    otherWindow = new Timeline.Window();
    otherWindow.isDynamic = true;
    assertThat(window).isNotEqualTo(otherWindow);

    otherWindow = new Timeline.Window();
    otherWindow.liveConfiguration = LiveConfiguration.UNSET;
    assertThat(window).isNotEqualTo(otherWindow);

    otherWindow = new Timeline.Window();
    otherWindow.isPlaceholder = true;
    assertThat(window).isNotEqualTo(otherWindow);

    otherWindow = new Timeline.Window();
    otherWindow.defaultPositionUs = C.TIME_UNSET;
    assertThat(window).isNotEqualTo(otherWindow);

    otherWindow = new Timeline.Window();
    otherWindow.durationUs = C.TIME_UNSET;
    assertThat(window).isNotEqualTo(otherWindow);

    otherWindow = new Timeline.Window();
    otherWindow.firstPeriodIndex = 1;
    assertThat(window).isNotEqualTo(otherWindow);

    otherWindow = new Timeline.Window();
    otherWindow.lastPeriodIndex = 1;
    assertThat(window).isNotEqualTo(otherWindow);

    otherWindow = new Timeline.Window();
    otherWindow.positionInFirstPeriodUs = C.TIME_UNSET;
    assertThat(window).isNotEqualTo(otherWindow);

    window = populateWindow(mediaItem, mediaItem.localConfiguration.tag);
    otherWindow =
        otherWindow.set(
            window.uid,
            window.mediaItem,
            window.manifest,
            window.presentationStartTimeMs,
            window.windowStartTimeMs,
            window.elapsedRealtimeEpochOffsetMs,
            window.isSeekable,
            window.isDynamic,
            window.liveConfiguration,
            window.defaultPositionUs,
            window.durationUs,
            window.firstPeriodIndex,
            window.lastPeriodIndex,
            window.positionInFirstPeriodUs);
    assertThat(window).isEqualTo(otherWindow);
  }

  @Test
  public void windowHashCode() {
    Timeline.Window window = new Timeline.Window();
    Timeline.Window otherWindow = new Timeline.Window();
    assertThat(window.hashCode()).isEqualTo(otherWindow.hashCode());

    window.mediaItem = new MediaItem.Builder().setMediaId("mediaId").setTag(new Object()).build();
    assertThat(window.hashCode()).isNotEqualTo(otherWindow.hashCode());
    otherWindow.mediaItem = window.mediaItem;
    assertThat(window.hashCode()).isEqualTo(otherWindow.hashCode());
  }

  @Test
  public void periodEquals() {
    Timeline.Period period = new Timeline.Period();
    assertThat(period).isEqualTo(new Timeline.Period());

    Timeline.Period otherPeriod = new Timeline.Period();
    otherPeriod.id = new Object();
    assertThat(period).isNotEqualTo(otherPeriod);

    otherPeriod = new Timeline.Period();
    otherPeriod.uid = new Object();
    assertThat(period).isNotEqualTo(otherPeriod);

    otherPeriod = new Timeline.Period();
    otherPeriod.windowIndex = 12;
    assertThat(period).isNotEqualTo(otherPeriod);

    otherPeriod = new Timeline.Period();
    otherPeriod.durationUs = 11L;
    assertThat(period).isNotEqualTo(otherPeriod);

    otherPeriod = new Timeline.Period();
    otherPeriod.originalDurationUs = 12L;
    assertThat(period).isNotEqualTo(otherPeriod);

    otherPeriod = new Timeline.Period();
    AdPlaybackState adPlaybackState =
        new AdPlaybackState(
            /* adsId= */ new Object(), /* adGroupTimesUs...= */ C.TIME_END_OF_SOURCE);
    otherPeriod.adPlaybackState = adPlaybackState;
    assertThat(period).isNotEqualTo(otherPeriod);

    otherPeriod = new Timeline.Period();
    otherPeriod.isPlaceholder = true;
    assertThat(period).isNotEqualTo(otherPeriod);

    otherPeriod = new Timeline.Period();
    period.id = new Object();
    period.uid = new Object();
    period.windowIndex = 1;
    period.durationUs = 123L;
    period.originalDurationUs = 456L;
    period.adPlaybackState = adPlaybackState;
    period.isPlaceholder = true;

    otherPeriod =
        otherPeriod.set(
            period.id,
            period.uid,
            period.windowIndex,
            period.durationUs,
            /* positionInWindowUs= */ 0,
            period.adPlaybackState,
            period.isPlaceholder,
            period.originalDurationUs);
    assertThat(period).isEqualTo(otherPeriod);
  }

  @Test
  public void periodHashCode() {
    Timeline.Period period = new Timeline.Period();
    Timeline.Period otherPeriod = new Timeline.Period();
    assertThat(period.hashCode()).isEqualTo(otherPeriod.hashCode());

    period.windowIndex = 12;
    assertThat(period.hashCode()).isNotEqualTo(otherPeriod.hashCode());
    otherPeriod.windowIndex = period.windowIndex;
    assertThat(period.hashCode()).isEqualTo(otherPeriod.hashCode());
  }

  @Test
  public void roundTripViaBundle_ofTimeline_yieldsEqualInstanceExceptIdsAndManifest() {
    AdPlaybackState adPlaybackState =
        new AdPlaybackState(/* adsId= */ null, /* adGroupTimesUs...= */ 10_000, 20_000);
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setPeriodCount(2)
                .setUid(new Object())
                .setDynamic(true)
                .setLive(true)
                .setDurationUs(2)
                .setDefaultPositionUs(22)
                .setWindowStartTimeUs(222)
                .setWindowPositionInFirstPeriodUs(222)
                .setAdPlaybackStates(ImmutableList.of(adPlaybackState, adPlaybackState))
                .setMediaItem(new MediaItem.Builder().setMediaId("mediaId2").build())
                .build(),
            new TimelineWindowDefinition.Builder()
                .setPeriodCount(3)
                .setUid(new Object())
                .setDynamic(true)
                .setLive(true)
                .setDurationUs(3)
                .setDefaultPositionUs(33)
                .setWindowStartTimeUs(333)
                .setWindowPositionInFirstPeriodUs(333)
                .setMediaItem(new MediaItem.Builder().setMediaId("mediaId3").build())
                .build());

    Timeline restoredTimeline =
        Timeline.fromBundle(
            timeline.toBundle(MediaLibraryInfo.INTERFACE_VERSION),
            MediaLibraryInfo.INTERFACE_VERSION);

    TimelineAsserts.assertEqualsExceptIdsAndManifest(
        /* expectedTimeline= */ timeline, /* actualTimeline= */ restoredTimeline);
  }

  @Test
  public void roundTripViaBundle_ofTimeline_preservesWindowIndices() {
    int windowCount = 10;
    FakeTimeline timeline = new FakeTimeline(windowCount);

    Timeline restoredTimeline =
        Timeline.fromBundle(
            timeline.toBundle(MediaLibraryInfo.INTERFACE_VERSION),
            MediaLibraryInfo.INTERFACE_VERSION);

    assertThat(restoredTimeline.getLastWindowIndex(/* shuffleModeEnabled= */ false))
        .isEqualTo(timeline.getLastWindowIndex(/* shuffleModeEnabled= */ false));
    assertThat(restoredTimeline.getLastWindowIndex(/* shuffleModeEnabled= */ true))
        .isEqualTo(timeline.getLastWindowIndex(/* shuffleModeEnabled= */ true));
    assertThat(restoredTimeline.getFirstWindowIndex(/* shuffleModeEnabled= */ false))
        .isEqualTo(timeline.getFirstWindowIndex(/* shuffleModeEnabled= */ false));
    assertThat(restoredTimeline.getFirstWindowIndex(/* shuffleModeEnabled= */ true))
        .isEqualTo(timeline.getFirstWindowIndex(/* shuffleModeEnabled= */ true));
    TimelineAsserts.assertEqualNextWindowIndices(
        timeline, restoredTimeline, Player.REPEAT_MODE_OFF, /* shuffleModeEnabled= */ false);
    TimelineAsserts.assertEqualNextWindowIndices(
        timeline, restoredTimeline, Player.REPEAT_MODE_OFF, /* shuffleModeEnabled= */ true);
    TimelineAsserts.assertEqualNextWindowIndices(
        timeline, restoredTimeline, Player.REPEAT_MODE_ONE, /* shuffleModeEnabled= */ false);
    TimelineAsserts.assertEqualNextWindowIndices(
        timeline, restoredTimeline, Player.REPEAT_MODE_ONE, /* shuffleModeEnabled= */ true);
    TimelineAsserts.assertEqualNextWindowIndices(
        timeline, restoredTimeline, Player.REPEAT_MODE_ALL, /* shuffleModeEnabled= */ false);
    TimelineAsserts.assertEqualNextWindowIndices(
        timeline, restoredTimeline, Player.REPEAT_MODE_ALL, /* shuffleModeEnabled= */ true);
    TimelineAsserts.assertEqualPreviousWindowIndices(
        timeline, restoredTimeline, Player.REPEAT_MODE_OFF, /* shuffleModeEnabled= */ false);
    TimelineAsserts.assertEqualPreviousWindowIndices(
        timeline, restoredTimeline, Player.REPEAT_MODE_OFF, /* shuffleModeEnabled= */ true);
    TimelineAsserts.assertEqualPreviousWindowIndices(
        timeline, restoredTimeline, Player.REPEAT_MODE_ONE, /* shuffleModeEnabled= */ false);
    TimelineAsserts.assertEqualPreviousWindowIndices(
        timeline, restoredTimeline, Player.REPEAT_MODE_ONE, /* shuffleModeEnabled= */ true);
    TimelineAsserts.assertEqualPreviousWindowIndices(
        timeline, restoredTimeline, Player.REPEAT_MODE_ALL, /* shuffleModeEnabled= */ false);
    TimelineAsserts.assertEqualPreviousWindowIndices(
        timeline, restoredTimeline, Player.REPEAT_MODE_ALL, /* shuffleModeEnabled= */ true);
  }

  @Test
  public void roundTripViaBundle_ofEmptyTimeline_returnsEmptyTimeline() {
    TimelineAsserts.assertEmpty(
        Timeline.fromBundle(
            Timeline.EMPTY.toBundle(MediaLibraryInfo.INTERFACE_VERSION),
            MediaLibraryInfo.INTERFACE_VERSION));
  }

  @Test
  public void window_toBundleSkipsDefaultValues_fromBundleRestoresThem() {
    Timeline.Window window = new Timeline.Window();
    // Please refrain from altering these default values since doing so would cause issues with
    // backwards compatibility.
    window.presentationStartTimeMs = C.TIME_UNSET;
    window.windowStartTimeMs = C.TIME_UNSET;
    window.elapsedRealtimeEpochOffsetMs = C.TIME_UNSET;
    window.durationUs = C.TIME_UNSET;
    window.mediaItem = new MediaItem.Builder().build();

    Bundle windowBundle = window.toBundle(MediaLibraryInfo.INTERFACE_VERSION);

    // Check that default values are skipped when bundling.
    assertThat(windowBundle.keySet()).isEmpty();

    Timeline.Window restoredWindow =
        Timeline.Window.fromBundle(windowBundle, MediaLibraryInfo.INTERFACE_VERSION);

    assertThat(restoredWindow.manifest).isNull();
    TimelineAsserts.assertWindowEqualsExceptUidAndManifest(
        /* expectedWindow= */ window, /* actualWindow= */ restoredWindow);
  }

  @Test
  public void roundTripViaBundle_ofWindow_yieldsEqualInstanceExceptUidAndManifest() {
    Timeline.Window window = new Timeline.Window();
    window.uid = new Object();
    window.mediaItem = new MediaItem.Builder().setMediaId("mediaId").build();
    window.manifest = new Object();
    window.presentationStartTimeMs = 111;
    window.windowStartTimeMs = 222;
    window.elapsedRealtimeEpochOffsetMs = 333;
    window.isSeekable = true;
    window.isDynamic = true;
    window.liveConfiguration =
        new LiveConfiguration.Builder()
            .setTargetOffsetMs(1)
            .setMinOffsetMs(2)
            .setMaxOffsetMs(3)
            .setMinPlaybackSpeed(0.5f)
            .setMaxPlaybackSpeed(1.5f)
            .build();
    window.isPlaceholder = true;
    window.defaultPositionUs = 444;
    window.durationUs = 555;
    window.firstPeriodIndex = 6;
    window.lastPeriodIndex = 7;
    window.positionInFirstPeriodUs = 888;

    Timeline.Window restoredWindow =
        Timeline.Window.fromBundle(
            window.toBundle(MediaLibraryInfo.INTERFACE_VERSION),
            MediaLibraryInfo.INTERFACE_VERSION);

    assertThat(restoredWindow.manifest).isNull();
    TimelineAsserts.assertWindowEqualsExceptUidAndManifest(
        /* expectedWindow= */ window, /* actualWindow= */ restoredWindow);
  }

  @Test
  public void period_toBundleSkipsDefaultValues_fromBundleRestoresThem() {
    Timeline.Period period = new Timeline.Period();
    // Please refrain from altering these default values since doing so would cause issues with
    // backwards compatibility.
    period.durationUs = C.TIME_UNSET;
    period.originalDurationUs = C.TIME_UNSET;

    Bundle periodBundle = period.toBundle(MediaLibraryInfo.INTERFACE_VERSION);

    // Check that default values are skipped when bundling.
    assertThat(periodBundle.keySet()).isEmpty();

    Timeline.Period restoredPeriod =
        Timeline.Period.fromBundle(periodBundle, MediaLibraryInfo.INTERFACE_VERSION);

    assertThat(restoredPeriod.id).isNull();
    assertThat(restoredPeriod.uid).isNull();
    TimelineAsserts.assertPeriodEqualsExceptIds(
        /* expectedPeriod= */ period, /* actualPeriod= */ restoredPeriod);
  }

  @Test
  public void roundTripViaBundle_ofPeriod_yieldsEqualInstanceExceptIds() {
    Timeline.Period period = new Timeline.Period();
    period.id = new Object();
    period.uid = new Object();
    period.windowIndex = 1;
    period.durationUs = 123_000;
    period.originalDurationUs = 456_000;
    period.positionInWindowUs = 4_000;
    period.isPlaceholder = true;

    Timeline.Period restoredPeriod =
        Timeline.Period.fromBundle(
            period.toBundle(MediaLibraryInfo.INTERFACE_VERSION),
            MediaLibraryInfo.INTERFACE_VERSION);

    assertThat(restoredPeriod.id).isNull();
    assertThat(restoredPeriod.uid).isNull();
    TimelineAsserts.assertPeriodEqualsExceptIds(
        /* expectedPeriod= */ period, /* actualPeriod= */ restoredPeriod);
  }

  @Test
  public void periodIsLivePostrollPlaceholder_recognizesLivePostrollPlaceholder() {
    FakeMultiPeriodLiveTimeline timeline =
        new FakeMultiPeriodLiveTimeline(
            /* availabilityStartTimeMs= */ 0,
            /* liveWindowDurationUs= */ 60_000_000,
            /* nowUs= */ 60_000_000,
            /* adSequencePattern= */ new boolean[] {false, true, true},
            /* periodDurationMsPattern= */ new long[] {
              PERIOD_DURATION_MS, AD_PERIOD_DURATION_MS, AD_PERIOD_DURATION_MS
            },
            /* isContentTimeline= */ false,
            /* populateAds= */ true,
            /* playedAds= */ false);

    assertThat(timeline.getPeriodCount()).isEqualTo(4);
    assertThat(
            timeline
                .getPeriod(/* periodIndex= */ 1, new Timeline.Period())
                .isLivePostrollPlaceholder(/* adGroupIndex= */ 0))
        .isFalse();
    assertThat(
            timeline
                .getPeriod(/* periodIndex= */ 1, new Timeline.Period())
                .isLivePostrollPlaceholder(/* adGroupIndex= */ 1))
        .isTrue();
  }

  @Test
  public void roundTripViaBundle_ofWindow_preservesStringUid() {
    Timeline.Window window = new Timeline.Window();
    window.uid = "string_uid";
    window.mediaItem = new MediaItem.Builder().setMediaId("mediaId").build();

    Timeline.Window restoredWindow =
        Timeline.Window.fromBundle(
            window.toBundle(MediaLibraryInfo.INTERFACE_VERSION),
            MediaLibraryInfo.INTERFACE_VERSION);

    assertThat(restoredWindow.uid).isEqualTo("string_uid");
  }

  @Test
  public void roundTripViaBundle_ofPeriod_preservesStringIds() {
    Timeline.Period period = new Timeline.Period();
    period.id = "string_id";
    period.uid = "string_uid";

    Timeline.Period restoredPeriod =
        Timeline.Period.fromBundle(
            period.toBundle(MediaLibraryInfo.INTERFACE_VERSION),
            MediaLibraryInfo.INTERFACE_VERSION);

    assertThat(restoredPeriod.id).isEqualTo("string_id");
    assertThat(restoredPeriod.uid).isEqualTo("string_uid");
  }

  @Test
  public void roundTripViaBundle_ofTimeline_preservesStringUidsAndSupportsLookup() {
    SimpleBasePlayer.State state =
        new SimpleBasePlayer.State.Builder()
            .setPlaylist(
                ImmutableList.of(
                    new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "window_uid_1").build()))
            .build();
    Timeline timeline = state.timeline;

    Timeline restoredTimeline =
        Timeline.fromBundle(
            timeline.toBundle(MediaLibraryInfo.INTERFACE_VERSION),
            MediaLibraryInfo.INTERFACE_VERSION);

    assertThat(restoredTimeline.getWindowCount()).isEqualTo(1);
    assertThat(restoredTimeline.getWindow(/* windowIndex= */ 0, new Timeline.Window()).uid)
        .isEqualTo("window_uid_1");

    assertThat(restoredTimeline.getPeriodCount()).isEqualTo(1);
    Timeline.Period period =
        restoredTimeline.getPeriod(/* periodIndex= */ 0, new Timeline.Period());
    assertThat(period.uid).isEqualTo("window_uid_1");

    assertThat(restoredTimeline.getIndexOfPeriod("window_uid_1")).isEqualTo(0);
    assertThat(restoredTimeline.getUidOfPeriod(0)).isEqualTo("window_uid_1");
  }

  @Test
  public void remotableTimeline_withNullPeriodUids_doesNotCrash() {
    Timeline.Window window = new Timeline.Window();
    window.uid = "window_uid";
    window.firstPeriodIndex = 0;
    window.lastPeriodIndex = 0;

    Timeline.Period period = new Timeline.Period();
    period.uid = null;

    Timeline.RemotableTimeline timeline =
        new Timeline.RemotableTimeline(
            ImmutableList.of(window), ImmutableList.of(period), new int[] {0});

    assertThat(timeline.getWindowCount()).isEqualTo(1);
    assertThat(timeline.getPeriodCount()).isEqualTo(1);
    Object assignedUid = timeline.getUidOfPeriod(0);
    assertThat(assignedUid).isNotNull();
    assertThat(timeline.getIndexOfPeriod(assignedUid)).isEqualTo(0);
    assertThat(timeline.getIndexOfPeriod(null)).isEqualTo(C.INDEX_UNSET);
  }

  @Test
  public void remotableTimeline_withMixedPeriodUids_preservesNonNullAndSanitizesNull() {
    Timeline.Window window = new Timeline.Window();
    window.uid = "window_uid";
    window.firstPeriodIndex = 0;
    window.lastPeriodIndex = 2;

    Timeline.Period period1 = new Timeline.Period();
    period1.uid = "period_1";
    Timeline.Period period2 = new Timeline.Period();
    period2.uid = null;
    Timeline.Period period3 = new Timeline.Period();
    period3.uid = "period_3";

    Timeline.RemotableTimeline timeline =
        new Timeline.RemotableTimeline(
            ImmutableList.of(window), ImmutableList.of(period1, period2, period3), new int[] {0});

    assertThat(timeline.getPeriodCount()).isEqualTo(3);
    assertThat(timeline.getUidOfPeriod(0)).isEqualTo("period_1");
    assertThat(timeline.getIndexOfPeriod("period_1")).isEqualTo(0);
    Object sanitizedUid = timeline.getUidOfPeriod(1);
    assertThat(sanitizedUid).isNotNull();
    assertThat(sanitizedUid).isNotEqualTo("period_1");
    assertThat(sanitizedUid).isNotEqualTo("period_3");
    assertThat(timeline.getIndexOfPeriod(sanitizedUid)).isEqualTo(1);
    assertThat(timeline.getUidOfPeriod(2)).isEqualTo("period_3");
    assertThat(timeline.getIndexOfPeriod("period_3")).isEqualTo(2);
  }

  @Test
  public void remotableTimeline_withDuplicatePeriodUids_resolvesToFirstOccurrence() {
    Timeline.Window window = new Timeline.Window();
    window.uid = "window_uid";
    window.firstPeriodIndex = 0;
    window.lastPeriodIndex = 2;

    Timeline.Period period1 = new Timeline.Period();
    period1.uid = "duplicate_uid";
    Timeline.Period period2 = new Timeline.Period();
    period2.uid = "other_uid";
    Timeline.Period period3 = new Timeline.Period();
    period3.uid = "duplicate_uid";

    Timeline.RemotableTimeline timeline =
        new Timeline.RemotableTimeline(
            ImmutableList.of(window), ImmutableList.of(period1, period2, period3), new int[] {0});

    assertThat(timeline.getIndexOfPeriod("duplicate_uid")).isEqualTo(0);
    assertThat(timeline.getUidOfPeriod(0)).isEqualTo("duplicate_uid");
    assertThat(timeline.getUidOfPeriod(1)).isEqualTo("other_uid");
    assertThat(timeline.getUidOfPeriod(2)).isEqualTo("duplicate_uid");
  }

  @Test
  public void remotableTimeline_serializationOfSanitizedUids_stripsAndRecreatesThem() {
    Timeline.Window window = new Timeline.Window();
    window.uid = "window_uid";
    window.firstPeriodIndex = 0;
    window.lastPeriodIndex = 0;

    Timeline.Period period = new Timeline.Period();
    period.uid = null; // Will be sanitized to Object

    Timeline.RemotableTimeline timeline =
        new Timeline.RemotableTimeline(
            ImmutableList.of(window), ImmutableList.of(period), new int[] {0});

    Object localSanitizedUid = timeline.getUidOfPeriod(0);
    assertThat(localSanitizedUid).isNotNull();

    // Serialize and deserialize
    Bundle bundle = timeline.toBundle(MediaLibraryInfo.INTERFACE_VERSION);
    Timeline restoredTimeline = Timeline.fromBundle(bundle, MediaLibraryInfo.INTERFACE_VERSION);

    assertThat(restoredTimeline.getPeriodCount()).isEqualTo(1);
    Object restoredUid = restoredTimeline.getUidOfPeriod(0);
    assertThat(restoredUid).isNotNull();
    // It should be a new Object, not equal to the local one (since it was stripped and recreated)
    assertThat(restoredUid).isNotEqualTo(localSanitizedUid);
    assertThat(restoredTimeline.getIndexOfPeriod(restoredUid)).isEqualTo(0);
  }

  @Test
  public void remotableTimeline_withDuplicateWindowUids_sanitizesThem() {
    Timeline.Window window1 = new Timeline.Window();
    window1.firstPeriodIndex = 0;
    window1.lastPeriodIndex = 0;

    Timeline.Window window2 = new Timeline.Window();
    window2.firstPeriodIndex = 1;
    window2.lastPeriodIndex = 1;

    Timeline.Period period1 = new Timeline.Period();
    period1.uid = "period_1";
    Timeline.Period period2 = new Timeline.Period();
    period2.uid = "period_2";

    Timeline.RemotableTimeline timeline =
        new Timeline.RemotableTimeline(
            ImmutableList.of(window1, window2),
            ImmutableList.of(period1, period2),
            new int[] {0, 1});

    assertThat(timeline.getWindowCount()).isEqualTo(2);

    Object uid1 = timeline.getWindow(/* windowIndex= */ 0, new Timeline.Window()).uid;
    Object uid2 = timeline.getWindow(/* windowIndex= */ 1, new Timeline.Window()).uid;

    assertThat(uid1).isNotEqualTo(Timeline.Window.SINGLE_WINDOW_UID);
    assertThat(uid2).isNotEqualTo(Timeline.Window.SINGLE_WINDOW_UID);
    assertThat(uid1).isNotEqualTo(uid2);
  }

  @SuppressWarnings("deprecation") // Populates the deprecated window.tag property.
  private static Timeline.Window populateWindow(
      @Nullable MediaItem mediaItem, @Nullable Object tag) {
    Timeline.Window window = new Timeline.Window();
    window.uid = new Object();
    window.tag = tag;
    window.mediaItem = mediaItem;
    window.manifest = new Object();
    window.presentationStartTimeMs = C.TIME_UNSET;
    window.windowStartTimeMs = C.TIME_UNSET;
    window.isSeekable = true;
    window.isDynamic = true;
    window.defaultPositionUs = C.TIME_UNSET;
    window.durationUs = C.TIME_UNSET;
    window.firstPeriodIndex = 1;
    window.lastPeriodIndex = 1;
    window.positionInFirstPeriodUs = C.TIME_UNSET;
    return window;
  }
}
