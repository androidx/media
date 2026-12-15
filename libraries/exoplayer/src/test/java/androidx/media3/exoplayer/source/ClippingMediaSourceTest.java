/*
 * Copyright (C) 2016 The Android Open Source Project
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

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.fail;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.Timeline.Period;
import androidx.media3.common.Timeline.Window;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.source.ClippingMediaSource.IllegalClippingException;
import androidx.media3.exoplayer.source.MaskingMediaSource.PlaceholderTimeline;
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId;
import androidx.media3.exoplayer.upstream.BandwidthMeter;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.FakeTimeline.TimelineWindowDefinition;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.MediaSourceTestRunner;
import androidx.media3.test.utils.TestUtil;
import androidx.media3.test.utils.TimelineAsserts;
import androidx.media3.test.utils.robolectric.RobolectricUtil;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link ClippingMediaSource}. */
@RunWith(AndroidJUnit4.class)
public final class ClippingMediaSourceTest {

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  private static final long TEST_PERIOD_DURATION_US = 1_000_000;
  private static final long TEST_CLIP_AMOUNT_US = 300_000;

  private Window window;
  private Period period;

  @Before
  public void setUp() {
    window = new Timeline.Window();
    period = new Timeline.Period();
  }

  @Test
  public void noClipping_returnsExpectedTimeline() throws IOException {
    Timeline timeline =
        new SinglePeriodTimeline(
            TEST_PERIOD_DURATION_US,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));

    Timeline clippedTimeline = getClippedTimeline(timeline, 0, TEST_PERIOD_DURATION_US);

    assertThat(clippedTimeline.getWindowCount()).isEqualTo(1);
    assertThat(clippedTimeline.getPeriodCount()).isEqualTo(1);
    assertThat(clippedTimeline.getWindow(0, window).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US);
    assertThat(clippedTimeline.getPeriod(0, period).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US);
    assertThat(clippedTimeline.getPeriod(0, period).getOriginalDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US);
  }

  @Test
  public void clipping_withUnseekableWindow_throws() throws IOException {
    Timeline timeline =
        new SinglePeriodTimeline(
            TEST_PERIOD_DURATION_US,
            /* isSeekable= */ false,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));

    // If the unseekable window isn't clipped, clipping succeeds.
    getClippedTimeline(timeline, 0, TEST_PERIOD_DURATION_US);
    try {
      // If the unseekable window is clipped, clipping fails.
      getClippedTimeline(timeline, 1, TEST_PERIOD_DURATION_US);
      fail("Expected clipping to fail.");
    } catch (IllegalClippingException e) {
      assertThat(e.reason).isEqualTo(IllegalClippingException.REASON_NOT_SEEKABLE_TO_START);
    }
  }

  @Test
  public void clipping_withUnseekableWindowWithUnknownDuration_throws() throws IOException {
    Timeline timeline =
        new SinglePeriodTimeline(
            /* durationUs= */ C.TIME_UNSET,
            /* isSeekable= */ false,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));

    // If the unseekable window isn't clipped, clipping succeeds.
    getClippedTimeline(timeline, /* startUs= */ 0, TEST_PERIOD_DURATION_US);
    try {
      // If the unseekable window is clipped, clipping fails.
      getClippedTimeline(timeline, /* startUs= */ 1, TEST_PERIOD_DURATION_US);
      fail("Expected clipping to fail.");
    } catch (IllegalClippingException e) {
      assertThat(e.reason).isEqualTo(IllegalClippingException.REASON_NOT_SEEKABLE_TO_START);
    }
  }

  @Test
  public void clipping_withUnseekableWindowAndAllowedUnseekableMedia_returnsExpectedTimeline()
      throws IOException {
    Timeline timeline =
        new SinglePeriodTimeline(
            TEST_PERIOD_DURATION_US,
            /* isSeekable= */ false,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));
    FakeMediaSource fakeMediaSource = new FakeMediaSource(timeline);
    ClippingMediaSource mediaSource =
        new ClippingMediaSource.Builder(fakeMediaSource)
            .setStartPositionUs(1)
            .setEndPositionUs(TEST_PERIOD_DURATION_US - 1)
            .setAllowUnseekableMedia(true)
            .build();

    Timeline clippedTimeline = getClippedTimelines(fakeMediaSource, mediaSource)[0];

    assertThat(clippedTimeline.getWindow(0, window).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - 2);
    assertThat(clippedTimeline.getPeriod(0, period).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - 1);
  }

  @Test
  public void clipping_startExceedsEnd_throws() throws IOException {
    Timeline timeline =
        new SinglePeriodTimeline(
            TEST_PERIOD_DURATION_US,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));
    long endUs = TEST_PERIOD_DURATION_US / 2;
    long startUs = endUs + 1; // Start slightly after endUs

    try {
      // Trying to clip with start time exceeding end time should throw an exception.
      getClippedTimeline(timeline, startUs, endUs);
      fail("Expected clipping to fail.");
    } catch (IllegalClippingException e) {
      assertThat(e.reason).isEqualTo(IllegalClippingException.REASON_START_EXCEEDS_END);
    }
  }

  @Test
  public void clipping_startOnly_returnsExpectedTimeline() throws IOException {
    Timeline timeline =
        new SinglePeriodTimeline(
            TEST_PERIOD_DURATION_US,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));

    Timeline clippedTimeline =
        getClippedTimeline(timeline, TEST_CLIP_AMOUNT_US, TEST_PERIOD_DURATION_US);
    assertThat(clippedTimeline.getWindow(0, window).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimeline.getPeriod(0, period).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US);
    assertThat(clippedTimeline.getPeriod(0, period).getOriginalDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US);
  }

  @Test
  public void clipping_endOnly_returnsExpectedTimeline() throws IOException {
    Timeline timeline =
        new SinglePeriodTimeline(
            TEST_PERIOD_DURATION_US,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));

    Timeline clippedTimeline =
        getClippedTimeline(timeline, 0, TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimeline.getWindow(0, window).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimeline.getPeriod(0, period).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimeline.getPeriod(0, period).getOriginalDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US);

    Timeline nestedClippedTimeline =
        getClippedTimeline(clippedTimeline, 0, TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US * 2);
    assertThat(nestedClippedTimeline.getPeriod(0, period).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US * 2);
    assertThat(nestedClippedTimeline.getPeriod(0, period).getOriginalDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US);
  }

  @Test
  public void clipping_startAndEndWithInitialPlaceHolderTimeline_returnsExpectedTimeline()
      throws IOException {
    // Timeline that's dynamic and not seekable. A child source might report such a timeline prior
    // to it having loaded sufficient data to establish its duration and seekability. Such timelines
    // should not result in clipping failure.
    Timeline timeline = new PlaceholderTimeline(MediaItem.fromUri(Uri.EMPTY));

    Timeline clippedTimeline =
        getClippedTimeline(
            timeline, TEST_CLIP_AMOUNT_US, TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US * 2);
    assertThat(clippedTimeline.getWindow(0, window).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US * 3);
    assertThat(clippedTimeline.getPeriod(0, period).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US * 2);
    assertThat(clippedTimeline.getPeriod(0, period).getOriginalDurationUs())
        .isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void clipping_toEndOfSourceWithDuration_setsDuration() throws IOException {
    // Create a child timeline that has a known duration.
    Timeline timeline =
        new SinglePeriodTimeline(
            /* durationUs= */ TEST_PERIOD_DURATION_US,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));

    // When clipping to the end, the clipped timeline should also have a duration.
    Timeline clippedTimeline =
        getClippedTimeline(timeline, TEST_CLIP_AMOUNT_US, C.TIME_END_OF_SOURCE);
    assertThat(clippedTimeline.getWindow(/* windowIndex= */ 0, window).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US);
  }

  @Test
  public void clipping_toEndOfSourceWithDurationAndStartExceedingDuration_returnsExpectedTimeline()
      throws IOException {
    Timeline timeline =
        new SinglePeriodTimeline(
            /* durationUs= */ TEST_PERIOD_DURATION_US,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));

    Timeline clippedTimeline =
        getClippedTimeline(
            timeline,
            /* startUs= */ TEST_PERIOD_DURATION_US + 100,
            /* endUs= */ C.TIME_END_OF_SOURCE);

    assertThat(clippedTimeline.getWindow(/* windowIndex= */ 0, window).getDurationUs())
        .isEqualTo(0);
    assertThat(clippedTimeline.getWindow(/* windowIndex= */ 0, window).getPositionInFirstPeriodUs())
        .isEqualTo(TEST_PERIOD_DURATION_US);
    assertThat(clippedTimeline.getPeriod(/* periodIndex= */ 0, period).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US);
  }

  @Test
  public void clipping_toEndOfSourceWithUnsetDuration_doesNotSetDuration() throws IOException {
    // Create a child timeline that has an unknown duration.
    Timeline timeline =
        new SinglePeriodTimeline(
            /* durationUs= */ C.TIME_UNSET,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));

    // When clipping to the end, the clipped timeline should also have an unset duration.
    Timeline clippedTimeline =
        getClippedTimeline(timeline, TEST_CLIP_AMOUNT_US, C.TIME_END_OF_SOURCE);
    assertThat(clippedTimeline.getWindow(/* windowIndex= */ 0, window).getDurationUs())
        .isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void clipping_startAndEnd_returnsExpectedTimeline() throws IOException {
    Timeline timeline =
        new SinglePeriodTimeline(
            TEST_PERIOD_DURATION_US,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));

    Timeline clippedTimeline =
        getClippedTimeline(
            timeline, TEST_CLIP_AMOUNT_US, TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US * 2);
    assertThat(clippedTimeline.getWindow(0, window).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US * 3);
    assertThat(clippedTimeline.getPeriod(0, period).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US * 2);
    assertThat(clippedTimeline.getPeriod(0, period).getOriginalDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US);
  }

  @Test
  public void clipping_fromDefaultPosition_returnsExpectedTimeline() throws IOException {
    Timeline timeline =
        new SinglePeriodTimeline(
            /* periodDurationUs= */ 3 * TEST_PERIOD_DURATION_US,
            /* windowDurationUs= */ TEST_PERIOD_DURATION_US,
            /* windowPositionInPeriodUs= */ TEST_PERIOD_DURATION_US,
            /* windowDefaultStartPositionUs= */ TEST_CLIP_AMOUNT_US,
            /* isSeekable= */ true,
            /* isDynamic= */ true,
            /* useLiveConfiguration= */ true,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));

    Timeline clippedTimeline = getClippedTimeline(timeline, /* durationUs= */ TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimeline.getWindow(0, window).getDurationUs()).isEqualTo(TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimeline.getWindow(0, window).getDefaultPositionUs()).isEqualTo(0);
    assertThat(clippedTimeline.getWindow(0, window).getPositionInFirstPeriodUs())
        .isEqualTo(TEST_PERIOD_DURATION_US + TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimeline.getPeriod(0, period).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US + 2 * TEST_CLIP_AMOUNT_US);
  }

  @Test
  public void clipping_allowDynamicUpdatesWithOverlappingLiveWindow_returnsExpectedTimelines()
      throws IOException {
    Timeline timeline1 =
        new SinglePeriodTimeline(
            /* periodDurationUs= */ 2 * TEST_PERIOD_DURATION_US,
            /* windowDurationUs= */ TEST_PERIOD_DURATION_US,
            /* windowPositionInPeriodUs= */ TEST_PERIOD_DURATION_US,
            /* windowDefaultStartPositionUs= */ TEST_CLIP_AMOUNT_US,
            /* isSeekable= */ true,
            /* isDynamic= */ true,
            /* useLiveConfiguration= */ true,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));
    Timeline timeline2 =
        new SinglePeriodTimeline(
            /* periodDurationUs= */ 3 * TEST_PERIOD_DURATION_US,
            /* windowDurationUs= */ TEST_PERIOD_DURATION_US,
            /* windowPositionInPeriodUs= */ 2 * TEST_PERIOD_DURATION_US,
            /* windowDefaultStartPositionUs= */ TEST_CLIP_AMOUNT_US,
            /* isSeekable= */ true,
            /* isDynamic= */ true,
            /* useLiveConfiguration= */ true,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));

    Timeline[] clippedTimelines =
        getClippedTimelines(
            /* startUs= */ 0,
            /* endUs= */ TEST_PERIOD_DURATION_US,
            /* allowDynamicUpdates= */ true,
            /* fromDefaultPosition= */ true,
            timeline1,
            timeline2);
    assertThat(clippedTimelines[0].getWindow(0, window).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimelines[0].getWindow(0, window).getDefaultPositionUs()).isEqualTo(0);
    assertThat(clippedTimelines[0].getWindow(0, window).isDynamic).isTrue();
    assertThat(clippedTimelines[0].getWindow(0, window).getPositionInFirstPeriodUs())
        .isEqualTo(TEST_PERIOD_DURATION_US + TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimelines[0].getPeriod(0, period).getDurationUs())
        .isEqualTo(2 * TEST_PERIOD_DURATION_US);
    assertThat(clippedTimelines[1].getWindow(0, window).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimelines[1].getWindow(0, window).getDefaultPositionUs()).isEqualTo(0);
    assertThat(clippedTimelines[1].getWindow(0, window).isDynamic).isTrue();
    assertThat(clippedTimelines[1].getWindow(0, window).getPositionInFirstPeriodUs())
        .isEqualTo(2 * TEST_PERIOD_DURATION_US + TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimelines[1].getPeriod(0, period).getDurationUs())
        .isEqualTo(3 * TEST_PERIOD_DURATION_US);
  }

  @Test
  public void clipping_allowDynamicUpdatesWithNonOverlappingLiveWindow_returnsExpectedTimeline()
      throws IOException {
    Timeline timeline1 =
        new SinglePeriodTimeline(
            /* periodDurationUs= */ 2 * TEST_PERIOD_DURATION_US,
            /* windowDurationUs= */ TEST_PERIOD_DURATION_US,
            /* windowPositionInPeriodUs= */ TEST_PERIOD_DURATION_US,
            /* windowDefaultStartPositionUs= */ TEST_CLIP_AMOUNT_US,
            /* isSeekable= */ true,
            /* isDynamic= */ true,
            /* useLiveConfiguration= */ true,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));
    Timeline timeline2 =
        new SinglePeriodTimeline(
            /* periodDurationUs= */ 4 * TEST_PERIOD_DURATION_US,
            /* windowDurationUs= */ TEST_PERIOD_DURATION_US,
            /* windowPositionInPeriodUs= */ 3 * TEST_PERIOD_DURATION_US,
            /* windowDefaultStartPositionUs= */ TEST_CLIP_AMOUNT_US,
            /* isSeekable= */ true,
            /* isDynamic= */ true,
            /* useLiveConfiguration= */ true,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));

    Timeline[] clippedTimelines =
        getClippedTimelines(
            /* startUs= */ 0,
            /* endUs= */ TEST_PERIOD_DURATION_US,
            /* allowDynamicUpdates= */ true,
            /* fromDefaultPosition= */ true,
            timeline1,
            timeline2);
    assertThat(clippedTimelines[0].getWindow(0, window).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimelines[0].getWindow(0, window).getDefaultPositionUs()).isEqualTo(0);
    assertThat(clippedTimelines[0].getWindow(0, window).isDynamic).isTrue();
    assertThat(clippedTimelines[0].getWindow(0, window).getPositionInFirstPeriodUs())
        .isEqualTo(TEST_PERIOD_DURATION_US + TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimelines[0].getPeriod(0, period).getDurationUs())
        .isEqualTo(2 * TEST_PERIOD_DURATION_US);
    assertThat(clippedTimelines[1].getWindow(0, window).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimelines[1].getWindow(0, window).getDefaultPositionUs()).isEqualTo(0);
    assertThat(clippedTimelines[1].getWindow(0, window).isDynamic).isTrue();
    assertThat(clippedTimelines[1].getWindow(0, window).getPositionInFirstPeriodUs())
        .isEqualTo(3 * TEST_PERIOD_DURATION_US + TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimelines[1].getPeriod(0, period).getDurationUs())
        .isEqualTo(4 * TEST_PERIOD_DURATION_US);
  }

  @Test
  public void clipping_disallowDynamicUpdatesWithOverlappingLiveWindow_returnsExpectedTimeline()
      throws IOException {
    Timeline timeline1 =
        new SinglePeriodTimeline(
            /* periodDurationUs= */ 2 * TEST_PERIOD_DURATION_US,
            /* windowDurationUs= */ TEST_PERIOD_DURATION_US,
            /* windowPositionInPeriodUs= */ TEST_PERIOD_DURATION_US,
            /* windowDefaultStartPositionUs= */ TEST_CLIP_AMOUNT_US,
            /* isSeekable= */ true,
            /* isDynamic= */ true,
            /* useLiveConfiguration= */ true,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));
    Timeline timeline2 =
        new SinglePeriodTimeline(
            /* periodDurationUs= */ 3 * TEST_PERIOD_DURATION_US,
            /* windowDurationUs= */ TEST_PERIOD_DURATION_US,
            /* windowPositionInPeriodUs= */ 2 * TEST_PERIOD_DURATION_US,
            /* windowDefaultStartPositionUs= */ TEST_CLIP_AMOUNT_US,
            /* isSeekable= */ true,
            /* isDynamic= */ true,
            /* useLiveConfiguration= */ true,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));

    Timeline[] clippedTimelines =
        getClippedTimelines(
            /* startUs= */ 0,
            /* endUs= */ TEST_PERIOD_DURATION_US,
            /* allowDynamicUpdates= */ false,
            /* fromDefaultPosition= */ true,
            timeline1,
            timeline2);
    assertThat(clippedTimelines[0].getWindow(0, window).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimelines[0].getWindow(0, window).getDefaultPositionUs()).isEqualTo(0);
    assertThat(clippedTimelines[0].getWindow(0, window).isDynamic).isTrue();
    assertThat(clippedTimelines[0].getWindow(0, window).getPositionInFirstPeriodUs())
        .isEqualTo(TEST_PERIOD_DURATION_US + TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimelines[0].getPeriod(0, period).getDurationUs())
        .isEqualTo(2 * TEST_PERIOD_DURATION_US);
    assertThat(clippedTimelines[1].getWindow(0, window).getDurationUs())
        .isEqualTo(TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimelines[1].getWindow(0, window).getDefaultPositionUs())
        .isEqualTo(TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimelines[1].getWindow(0, window).isDynamic).isFalse();
    assertThat(clippedTimelines[1].getWindow(0, window).getPositionInFirstPeriodUs())
        .isEqualTo(2 * TEST_PERIOD_DURATION_US);
    assertThat(clippedTimelines[1].getPeriod(0, period).getDurationUs())
        .isEqualTo(2 * TEST_PERIOD_DURATION_US + TEST_CLIP_AMOUNT_US);
  }

  @Test
  public void clipping_disallowDynamicUpdatesWithNonOverlappingLiveWindow_returnsExpectedTimeline()
      throws IOException {
    Timeline timeline1 =
        new SinglePeriodTimeline(
            /* periodDurationUs= */ 2 * TEST_PERIOD_DURATION_US,
            /* windowDurationUs= */ TEST_PERIOD_DURATION_US,
            /* windowPositionInPeriodUs= */ TEST_PERIOD_DURATION_US,
            /* windowDefaultStartPositionUs= */ TEST_CLIP_AMOUNT_US,
            /* isSeekable= */ true,
            /* isDynamic= */ true,
            /* useLiveConfiguration= */ true,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));
    Timeline timeline2 =
        new SinglePeriodTimeline(
            /* periodDurationUs= */ 4 * TEST_PERIOD_DURATION_US,
            /* windowDurationUs= */ TEST_PERIOD_DURATION_US,
            /* windowPositionInPeriodUs= */ 3 * TEST_PERIOD_DURATION_US,
            /* windowDefaultStartPositionUs= */ TEST_CLIP_AMOUNT_US,
            /* isSeekable= */ true,
            /* isDynamic= */ true,
            /* useLiveConfiguration= */ true,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));

    Timeline[] clippedTimelines =
        getClippedTimelines(
            /* startUs= */ 0,
            /* endUs= */ TEST_PERIOD_DURATION_US,
            /* allowDynamicUpdates= */ false,
            /* fromDefaultPosition= */ true,
            timeline1,
            timeline2);
    assertThat(clippedTimelines[0].getWindow(0, window).getDurationUs())
        .isEqualTo(TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimelines[0].getWindow(0, window).getDefaultPositionUs()).isEqualTo(0);
    assertThat(clippedTimelines[0].getWindow(0, window).isDynamic).isTrue();
    assertThat(clippedTimelines[0].getWindow(0, window).getPositionInFirstPeriodUs())
        .isEqualTo(TEST_PERIOD_DURATION_US + TEST_CLIP_AMOUNT_US);
    assertThat(clippedTimelines[0].getPeriod(0, period).getDurationUs())
        .isEqualTo(2 * TEST_PERIOD_DURATION_US);
    assertThat(clippedTimelines[1].getWindow(0, window).getDurationUs()).isEqualTo(0);
    assertThat(clippedTimelines[1].getWindow(0, window).getDefaultPositionUs()).isEqualTo(0);
    assertThat(clippedTimelines[1].getWindow(0, window).isDynamic).isFalse();
    assertThat(clippedTimelines[1].getWindow(0, window).getPositionInFirstPeriodUs())
        .isEqualTo(3 * TEST_PERIOD_DURATION_US);
    assertThat(clippedTimelines[1].getPeriod(0, period).getDurationUs())
        .isEqualTo(3 * TEST_PERIOD_DURATION_US);
  }

  @Test
  public void returnsExpectedTimeline_multiWindowAndPeriod_setsCorrectIndices() throws IOException {
    Timeline timeline =
        new FakeTimeline(
            new TimelineWindowDefinition.Builder()
                .setUid(111)
                .setDurationUs(TEST_PERIOD_DURATION_US)
                .build());
    Timeline clippedTimeline =
        getClippedTimeline(
            timeline, TEST_CLIP_AMOUNT_US, TEST_PERIOD_DURATION_US - TEST_CLIP_AMOUNT_US);
    TimelineAsserts.assertWindowTags(clippedTimeline, 111);
    TimelineAsserts.assertPeriodCounts(clippedTimeline, 1);
    TimelineAsserts.assertPreviousWindowIndices(
        clippedTimeline, Player.REPEAT_MODE_OFF, false, C.INDEX_UNSET);
    TimelineAsserts.assertPreviousWindowIndices(clippedTimeline, Player.REPEAT_MODE_ONE, false, 0);
    TimelineAsserts.assertPreviousWindowIndices(clippedTimeline, Player.REPEAT_MODE_ALL, false, 0);
    TimelineAsserts.assertNextWindowIndices(
        clippedTimeline, Player.REPEAT_MODE_OFF, false, C.INDEX_UNSET);
    TimelineAsserts.assertNextWindowIndices(clippedTimeline, Player.REPEAT_MODE_ONE, false, 0);
    TimelineAsserts.assertNextWindowIndices(clippedTimeline, Player.REPEAT_MODE_ALL, false, 0);
  }

  @Test
  public void canUpdateMediaItem_withIrrelevantFieldsChanged_returnsTrue() {
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setMediaId("id")
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(1).build())
            .build();
    MediaItem updatedMediaItem =
        TestUtil.buildFullyCustomizedMediaItem()
            .buildUpon()
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(1).build())
            .build();
    MediaSource mediaSource = buildMediaSource(initialMediaItem);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isTrue();
  }

  @Test
  public void canUpdateMediaItem_withChangedClippingConfiguration_returnsFalse() {
    Flags.disableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setMediaId("id")
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(1).build())
            .build();
    MediaItem updatedMediaItem =
        new MediaItem.Builder()
            .setMediaId("id")
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(2).build())
            .build();
    MediaSource mediaSource = buildMediaSource(initialMediaItem);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isFalse();
  }

  @Test
  public void
      canUpdateMediaItem_withChangedClippingConfigurationAndClippingInMediaPeriod_returnsTrue() {
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setMediaId("id")
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(1).build())
            .build();
    MediaItem updatedMediaItem =
        new MediaItem.Builder()
            .setMediaId("id")
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(2).build())
            .build();
    FakeMediaSource fakeMediaSource = new FakeMediaSource();
    fakeMediaSource.setCanUpdateMediaItems(true);
    fakeMediaSource.updateMediaItem(initialMediaItem);
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    ClippingMediaSource mediaSource =
        new ClippingMediaSource.Builder(fakeMediaSource).setStartPositionMs(1).build();

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isTrue();
  }

  @Test
  public void canUpdateMediaItem_setterFalseAndFlagEnabled_returnsTrue() {
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setMediaId("id")
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(1).build())
            .build();
    MediaItem updatedMediaItem =
        initialMediaItem
            .buildUpon()
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(2).build())
            .build();
    MediaSource mediaSource =
        buildMediaSourceWithClippingInMediaPeriod(
            initialMediaItem, /* enableClippingInMediaPeriod= */ false);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isTrue();
  }

  @Test
  public void canUpdateMediaItem_setterTrueAndFlagDisabled_returnsTrue() {
    Flags.disableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setMediaId("id")
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(1).build())
            .build();
    MediaItem updatedMediaItem =
        initialMediaItem
            .buildUpon()
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(2).build())
            .build();
    MediaSource mediaSource =
        buildMediaSourceWithClippingInMediaPeriod(
            initialMediaItem, /* enableClippingInMediaPeriod= */ true);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isTrue();
  }

  @Test
  public void canUpdateMediaItem_setterFalseAndFlagDisabled_returnsFalse() {
    Flags.disableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    MediaItem initialMediaItem =
        new MediaItem.Builder()
            .setMediaId("id")
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(1).build())
            .build();
    MediaItem updatedMediaItem =
        initialMediaItem
            .buildUpon()
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(2).build())
            .build();
    MediaSource mediaSource =
        buildMediaSourceWithClippingInMediaPeriod(
            initialMediaItem, /* enableClippingInMediaPeriod= */ false);

    boolean canUpdateMediaItem = mediaSource.canUpdateMediaItem(updatedMediaItem);

    assertThat(canUpdateMediaItem).isFalse();
  }

  @Test
  public void updateMediaItem_createsTimelineWithUpdatedItem() throws Exception {
    MediaItem initialMediaItem = new MediaItem.Builder().setUri("http://test.test").build();
    MediaItem updatedMediaItem = new MediaItem.Builder().setUri("http://test2.test").build();
    MediaSource mediaSource = buildMediaSource(initialMediaItem);
    AtomicReference<Timeline> timelineReference = new AtomicReference<>();

    mediaSource.updateMediaItem(updatedMediaItem);
    mediaSource.prepareSource(
        (source, timeline) -> timelineReference.set(timeline),
        PlayerId.UNSET,
        BandwidthMeter.NO_OP);
    RobolectricUtil.runMainLooperUntil(() -> timelineReference.get() != null);

    assertThat(
            timelineReference
                .get()
                .getWindow(/* windowIndex= */ 0, new Timeline.Window())
                .mediaItem)
        .isEqualTo(updatedMediaItem);
  }

  @Test
  public void updateMediaItem_withStartAndEndPositionChange_updatesTimelineAndMediaPeriods()
      throws Exception {
    Timeline timeline =
        new SinglePeriodTimeline(
            TEST_PERIOD_DURATION_US,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));
    FakeMediaSource fakeMediaSource = new FakeMediaSource(timeline);
    fakeMediaSource.setCanUpdateMediaItems(true);
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    ClippingMediaSource mediaSource =
        new ClippingMediaSource.Builder(fakeMediaSource)
            .setStartPositionUs(100_000)
            .setEndPositionUs(900_000)
            .build();
    MediaSourceTestRunner testRunner = new MediaSourceTestRunner(mediaSource);

    try {
      Timeline clippedTimeline = testRunner.prepareSource();
      ClippingMediaPeriod mediaPeriod =
          (ClippingMediaPeriod)
              testRunner.createPeriod(
                  new MediaPeriodId(
                      clippedTimeline.getUidOfPeriod(0), /* windowSequenceNumber= */ 0));
      assertThat(mediaPeriod.startUs).isEqualTo(100_000);
      assertThat(mediaPeriod.endUs).isEqualTo(900_000);

      MediaItem updatedMediaItem =
          new MediaItem.Builder()
              .setUri(Uri.EMPTY)
              .setClippingConfiguration(
                  new MediaItem.ClippingConfiguration.Builder()
                      .setStartPositionUs(200_000)
                      .setEndPositionUs(800_000)
                      .build())
              .build();
      testRunner.runOnPlaybackThread(() -> mediaSource.updateMediaItem(updatedMediaItem));
      Timeline updatedClippedTimeline = testRunner.assertTimelineChangeBlocking();

      assertThat(updatedClippedTimeline.getWindow(0, window).getDurationUs()).isEqualTo(600_000);
      assertThat(mediaPeriod.startUs).isEqualTo(200_000);
      assertThat(mediaPeriod.endUs).isEqualTo(800_000);
    } finally {
      testRunner.release();
    }
  }

  @Test
  public void updateMediaItem_withDefaultPositionChange_updatesPeriodsCorrectly() throws Exception {
    long defaultPositionUs = 300_000;
    Timeline timeline =
        new SinglePeriodTimeline(
            /* periodDurationUs= */ TEST_PERIOD_DURATION_US,
            /* windowDurationUs= */ TEST_PERIOD_DURATION_US - defaultPositionUs,
            /* windowPositionInPeriodUs= */ 0,
            /* windowDefaultStartPositionUs= */ defaultPositionUs,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));
    FakeMediaSource fakeMediaSource = new FakeMediaSource(timeline);
    fakeMediaSource.setCanUpdateMediaItems(true);
    // Initial: start=100ms relative to window (so 100ms in period if not relative to default)
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    ClippingMediaSource mediaSource =
        new ClippingMediaSource.Builder(fakeMediaSource).setStartPositionUs(100_000).build();
    MediaSourceTestRunner testRunner = new MediaSourceTestRunner(mediaSource);

    try {
      Timeline clippedTimeline = testRunner.prepareSource();
      ClippingMediaPeriod mediaPeriod =
          (ClippingMediaPeriod)
              testRunner.createPeriod(
                  new MediaPeriodId(
                      clippedTimeline.getUidOfPeriod(0), /* windowSequenceNumber= */ 0));
      assertThat(mediaPeriod.startUs).isEqualTo(100_000);

      // Change to relative to default position.
      // Expected new periodStartUs = windowPositionInPeriodUs(0) + defaultPosition(300ms) +
      // startPosition(100ms) = 400ms.
      MediaItem updatedMediaItem =
          new MediaItem.Builder()
              .setUri(Uri.EMPTY)
              .setClippingConfiguration(
                  new MediaItem.ClippingConfiguration.Builder()
                      .setStartPositionUs(100_000)
                      .setRelativeToDefaultPosition(true)
                      .build())
              .build();
      testRunner.runOnPlaybackThread(() -> mediaSource.updateMediaItem(updatedMediaItem));
      testRunner.assertTimelineChangeBlocking();

      assertThat(mediaPeriod.startUs).isEqualTo(400_000);
    } finally {
      testRunner.release();
    }
  }

  @Test
  public void updateMediaItem_withRelativeToLiveWindowChange_updatesPeriodsCorrectly()
      throws Exception {
    Timeline timeline =
        new SinglePeriodTimeline(
            /* periodDurationUs= */ 3 * TEST_PERIOD_DURATION_US,
            /* windowDurationUs= */ TEST_PERIOD_DURATION_US,
            /* windowPositionInPeriodUs= */ TEST_PERIOD_DURATION_US,
            /* windowDefaultStartPositionUs= */ 0,
            /* isSeekable= */ true,
            /* isDynamic= */ true,
            /* useLiveConfiguration= */ true,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));
    FakeMediaSource fakeMediaSource = new FakeMediaSource(timeline);
    fakeMediaSource.setCanUpdateMediaItems(true);
    // Initial: relativeToLiveWindow = true
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    ClippingMediaSource mediaSource =
        new ClippingMediaSource.Builder(fakeMediaSource)
            .setAllowDynamicClippingUpdates(true)
            .setStartPositionUs(100_000)
            .build();
    MediaSourceTestRunner testRunner = new MediaSourceTestRunner(mediaSource);

    try {
      Timeline clippedTimeline = testRunner.prepareSource();
      ClippingMediaPeriod mediaPeriod =
          (ClippingMediaPeriod)
              testRunner.createPeriod(
                  new MediaPeriodId(
                      clippedTimeline.getUidOfPeriod(0), /* windowSequenceNumber= */ 0));
      // periodStartUs = 1s (window position) + 100ms (start pos) = 1.1s
      assertThat(mediaPeriod.startUs).isEqualTo(1_100_000);

      // Transition to non-dynamic (freezing it).
      MediaItem updatedMediaItem =
          new MediaItem.Builder()
              .setUri(Uri.EMPTY)
              .setClippingConfiguration(
                  new MediaItem.ClippingConfiguration.Builder()
                      .setStartPositionUs(100_000)
                      .setRelativeToLiveWindow(false)
                      .build())
              .build();
      testRunner.runOnPlaybackThread(() -> mediaSource.updateMediaItem(updatedMediaItem));
      testRunner.assertTimelineChangeBlocking();

      // At this point, it was already 1.1s. It should remain 1.1s even if the window moves.
      assertThat(mediaPeriod.startUs).isEqualTo(1_100_000);

      // Now move the window.
      Timeline timeline2 =
          new SinglePeriodTimeline(
              /* periodDurationUs= */ 4 * TEST_PERIOD_DURATION_US,
              /* windowDurationUs= */ TEST_PERIOD_DURATION_US,
              /* windowPositionInPeriodUs= */ 2 * TEST_PERIOD_DURATION_US,
              /* windowDefaultStartPositionUs= */ 0,
              /* isSeekable= */ true,
              /* isDynamic= */ true,
              /* useLiveConfiguration= */ true,
              /* manifest= */ null,
              MediaItem.fromUri(Uri.EMPTY));
      fakeMediaSource.setNewSourceInfo(timeline2);
      Timeline updatedClippedTimeline = testRunner.assertTimelineChangeBlocking();

      // The window moved 1s forward in the period, but periodStartUs was frozen at 1.1s.
      assertThat(mediaPeriod.startUs).isEqualTo(1_100_000);
      // Window start in period was 2s. windowStartUs = 1.1s - 2s = -0.9s.
      // Actually ClippingTimeline clamps it at 0.
      assertThat(updatedClippedTimeline.getWindow(0, window).getPositionInFirstPeriodUs())
          .isEqualTo(2_000_000);
    } finally {
      testRunner.release();
    }
  }

  @Test
  public void updateMediaItem_toEndOfSource_updatesPeriodsCorrectly() throws Exception {
    Timeline timeline =
        new SinglePeriodTimeline(
            TEST_PERIOD_DURATION_US,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));
    FakeMediaSource fakeMediaSource = new FakeMediaSource(timeline);
    fakeMediaSource.setCanUpdateMediaItems(true);
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    ClippingMediaSource mediaSource =
        new ClippingMediaSource.Builder(fakeMediaSource)
            .setStartPositionUs(100_000)
            .setEndPositionUs(900_000)
            .build();
    MediaSourceTestRunner testRunner = new MediaSourceTestRunner(mediaSource);

    try {
      Timeline clippedTimeline = testRunner.prepareSource();
      ClippingMediaPeriod mediaPeriod =
          (ClippingMediaPeriod)
              testRunner.createPeriod(
                  new MediaPeriodId(
                      clippedTimeline.getUidOfPeriod(0), /* windowSequenceNumber= */ 0));
      assertThat(mediaPeriod.endUs).isEqualTo(900_000);

      // Change to end of source.
      MediaItem updatedMediaItem =
          new MediaItem.Builder()
              .setUri(Uri.EMPTY)
              .setClippingConfiguration(
                  new MediaItem.ClippingConfiguration.Builder()
                      .setStartPositionUs(100_000)
                      .setEndPositionUs(C.TIME_END_OF_SOURCE)
                      .build())
              .build();
      testRunner.runOnPlaybackThread(() -> mediaSource.updateMediaItem(updatedMediaItem));
      Timeline updatedTimeline = testRunner.assertTimelineChangeBlocking();

      assertThat(updatedTimeline.getWindow(0, window).getDurationUs())
          .isEqualTo(TEST_PERIOD_DURATION_US - 100_000);
      assertThat(mediaPeriod.endUs).isEqualTo(C.TIME_END_OF_SOURCE);
    } finally {
      testRunner.release();
    }
  }

  // SilenceMediaSource does not refresh its timeline on updateMediaItem. See b/591095485.
  @Test
  public void updateMediaItem_withoutChildRefresh_updatesWindowMediaItem() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    SilenceMediaSource silenceMediaSource = new SilenceMediaSource(TEST_PERIOD_DURATION_US);
    ClippingMediaSource mediaSource =
        new ClippingMediaSource.Builder(silenceMediaSource)
            .setStartPositionUs(100_000)
            .setEndPositionUs(900_000)
            .build();
    MediaSourceTestRunner testRunner = new MediaSourceTestRunner(mediaSource);
    try {
      testRunner.prepareSource();
      MediaItem firstUpdatedMediaItem =
          new MediaItem.Builder()
              .setMediaId("updated1")
              .setClippingConfiguration(
                  new MediaItem.ClippingConfiguration.Builder()
                      .setStartPositionUs(200_000)
                      .setEndPositionUs(800_000)
                      .build())
              .build();
      MediaItem secondUpdatedMediaItem =
          new MediaItem.Builder()
              .setMediaId("updated2")
              .setClippingConfiguration(MediaItem.ClippingConfiguration.UNSET)
              .build();

      testRunner.runOnPlaybackThread(() -> mediaSource.updateMediaItem(firstUpdatedMediaItem));
      Timeline firstUpdatedTimeline = testRunner.assertTimelineChangeBlocking();
      testRunner.runOnPlaybackThread(() -> mediaSource.updateMediaItem(secondUpdatedMediaItem));
      Timeline secondUpdatedTimeline = testRunner.assertTimelineChangeBlocking();

      Window firstUpdatedWindow =
          firstUpdatedTimeline.getWindow(/* windowIndex= */ 0, new Window());
      assertThat(firstUpdatedWindow.mediaItem).isEqualTo(firstUpdatedMediaItem);
      assertThat(firstUpdatedWindow.getDurationUs()).isEqualTo(600_000);
      Window secondUpdatedWindow =
          secondUpdatedTimeline.getWindow(/* windowIndex= */ 0, new Window());
      assertThat(secondUpdatedWindow.mediaItem).isEqualTo(secondUpdatedMediaItem);
      assertThat(secondUpdatedWindow.getDurationUs()).isEqualTo(TEST_PERIOD_DURATION_US);
    } finally {
      testRunner.release();
    }
  }

  // SilenceMediaSource does not refresh its timeline on updateMediaItem. See b/591095485.
  @Test
  public void updateMediaItem_periodClippingDisabled_preservesItemOnRelease() throws Exception {
    Flags.disableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    SilenceMediaSource silenceMediaSource = new SilenceMediaSource(TEST_PERIOD_DURATION_US);
    ClippingMediaSource mediaSource =
        new ClippingMediaSource.Builder(silenceMediaSource)
            .setStartPositionUs(100_000)
            .setEndPositionUs(900_000)
            .build();
    MediaSourceTestRunner testRunner = new MediaSourceTestRunner(mediaSource);
    try {
      Timeline initialTimeline = testRunner.prepareSource();
      MediaPeriod mediaPeriod =
          testRunner.createPeriod(
              new MediaPeriodId(initialTimeline.getUidOfPeriod(0), /* windowSequenceNumber= */ 0));
      MediaItem updatedMediaItem = new MediaItem.Builder().setMediaId("updated").build();
      assertThat(mediaSource.canUpdateMediaItem(updatedMediaItem)).isTrue();

      testRunner.runOnPlaybackThread(() -> mediaSource.updateMediaItem(updatedMediaItem));
      testRunner.assertNoTimelineChange();
      testRunner.releasePeriod(mediaPeriod);
      Timeline timelineAfterRelease = testRunner.assertTimelineChangeBlocking();

      Window updatedWindow = timelineAfterRelease.getWindow(/* windowIndex= */ 0, new Window());
      assertThat(updatedWindow.mediaItem).isEqualTo(updatedMediaItem);
      assertThat(updatedWindow.getDurationUs()).isEqualTo(800_000);
    } finally {
      testRunner.release();
    }
  }

  // SilenceMediaSource does not refresh its timeline on updateMediaItem. See b/591095485.
  @Test
  public void updateMediaItem_unchangedClippingConfig_preservesItemOnRelease() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    SilenceMediaSource silenceMediaSource = new SilenceMediaSource(TEST_PERIOD_DURATION_US);
    ClippingMediaSource mediaSource =
        new ClippingMediaSource.Builder(silenceMediaSource)
            .setStartPositionUs(100_000)
            .setEndPositionUs(900_000)
            .build();
    MediaSourceTestRunner testRunner = new MediaSourceTestRunner(mediaSource);
    try {
      Timeline initialTimeline = testRunner.prepareSource();
      MediaPeriod mediaPeriod =
          testRunner.createPeriod(
              new MediaPeriodId(initialTimeline.getUidOfPeriod(0), /* windowSequenceNumber= */ 0));
      MediaItem updatedMediaItem =
          new MediaItem.Builder()
              .setMediaId("updated")
              .setClippingConfiguration(
                  new MediaItem.ClippingConfiguration.Builder()
                      .setStartPositionUs(100_000)
                      .setEndPositionUs(900_000)
                      .build())
              .build();
      assertThat(mediaSource.canUpdateMediaItem(updatedMediaItem)).isTrue();

      testRunner.runOnPlaybackThread(() -> mediaSource.updateMediaItem(updatedMediaItem));
      testRunner.assertNoTimelineChange();
      testRunner.releasePeriod(mediaPeriod);
      Timeline timelineAfterRelease = testRunner.assertTimelineChangeBlocking();

      Window updatedWindow = timelineAfterRelease.getWindow(/* windowIndex= */ 0, new Window());
      assertThat(updatedWindow.mediaItem).isEqualTo(updatedMediaItem);
      assertThat(updatedWindow.getDurationUs()).isEqualTo(800_000);
    } finally {
      testRunner.release();
    }
  }

  @Test
  public void updateMediaItem_afterClippingError_doesNotRefreshTimeline() throws Exception {
    Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    Timeline initialTimeline =
        new SinglePeriodTimeline(
            TEST_PERIOD_DURATION_US,
            /* isSeekable= */ true,
            /* isDynamic= */ false,
            /* useLiveConfiguration= */ false,
            /* manifest= */ null,
            MediaItem.fromUri(Uri.EMPTY));
    FakeMediaSource fakeMediaSource = new FakeMediaSource(initialTimeline);
    fakeMediaSource.setCanUpdateMediaItems(true);
    ClippingMediaSource mediaSource =
        new ClippingMediaSource.Builder(fakeMediaSource)
            .setStartPositionUs(100_000)
            .setEndPositionUs(900_000)
            .build();
    MediaSourceTestRunner testRunner = new MediaSourceTestRunner(mediaSource);
    try {
      testRunner.prepareSource();
      Timeline twoPeriodTimeline =
          new FakeTimeline(new TimelineWindowDefinition.Builder().setPeriodCount(2).build());
      fakeMediaSource.setNewSourceInfo(twoPeriodTimeline);
      MediaItem updatedMediaItem =
          new MediaItem.Builder()
              .setMediaId("updated")
              .setClippingConfiguration(
                  new MediaItem.ClippingConfiguration.Builder()
                      .setStartPositionUs(200_000)
                      .setEndPositionUs(800_000)
                      .build())
              .build();

      testRunner.runOnPlaybackThread(() -> mediaSource.updateMediaItem(updatedMediaItem));

      testRunner.assertNoTimelineChange();
      IllegalClippingException error =
          assertThrows(
              IllegalClippingException.class, mediaSource::maybeThrowSourceInfoRefreshError);
      assertThat(error.reason).isEqualTo(IllegalClippingException.REASON_INVALID_PERIOD_COUNT);
    } finally {
      testRunner.release();
    }
  }

  private static MediaSource buildMediaSource(MediaItem mediaItem) {
    FakeMediaSource fakeMediaSource = new FakeMediaSource();
    fakeMediaSource.setCanUpdateMediaItems(true);
    fakeMediaSource.updateMediaItem(mediaItem);
    return new ClippingMediaSource.Builder(fakeMediaSource)
        .setStartPositionMs(mediaItem.clippingConfiguration.startPositionMs)
        .setEndPositionMs(mediaItem.clippingConfiguration.endPositionMs)
        .setEnableInitialDiscontinuity(!mediaItem.clippingConfiguration.startsAtKeyFrame)
        .setAllowDynamicClippingUpdates(mediaItem.clippingConfiguration.relativeToLiveWindow)
        .setRelativeToDefaultPosition(mediaItem.clippingConfiguration.relativeToDefaultPosition)
        .setAllowUnseekableMedia(mediaItem.clippingConfiguration.allowUnseekableMedia)
        .build();
  }

  private static MediaSource buildMediaSourceWithClippingInMediaPeriod(
      MediaItem mediaItem, boolean enableClippingInMediaPeriod) {
    FakeMediaSource fakeMediaSource = new FakeMediaSource();
    fakeMediaSource.setCanUpdateMediaItems(true);
    fakeMediaSource.updateMediaItem(mediaItem);
    return new ClippingMediaSource.Builder(fakeMediaSource)
        .setClippingConfiguration(mediaItem.clippingConfiguration)
        .setEnableClippingInMediaPeriod(enableClippingInMediaPeriod)
        .build();
  }

  /**
   * Wraps the specified timeline in a {@link ClippingMediaSource} and returns the clipped timeline.
   */
  private static Timeline getClippedTimeline(Timeline timeline, long startUs, long endUs)
      throws IOException {
    FakeMediaSource fakeMediaSource = new FakeMediaSource(timeline);
    ClippingMediaSource mediaSource =
        new ClippingMediaSource.Builder(fakeMediaSource)
            .setStartPositionUs(startUs)
            .setEndPositionUs(endUs)
            .build();
    return getClippedTimelines(fakeMediaSource, mediaSource)[0];
  }

  /**
   * Wraps the specified timeline in a {@link ClippingMediaSource} and returns the clipped timeline.
   */
  private static Timeline getClippedTimeline(Timeline timeline, long durationUs)
      throws IOException {
    FakeMediaSource fakeMediaSource = new FakeMediaSource(timeline);
    ClippingMediaSource mediaSource =
        new ClippingMediaSource.Builder(fakeMediaSource)
            .setEndPositionUs(durationUs)
            .setRelativeToDefaultPosition(true)
            .build();
    return getClippedTimelines(fakeMediaSource, mediaSource)[0];
  }

  /**
   * Wraps the specified timelines in a {@link ClippingMediaSource} and returns the clipped timeline
   * for each timeline update.
   */
  private static Timeline[] getClippedTimelines(
      long startUs,
      long endUs,
      boolean allowDynamicUpdates,
      boolean fromDefaultPosition,
      Timeline firstTimeline,
      Timeline... additionalTimelines)
      throws IOException {
    FakeMediaSource fakeMediaSource = new FakeMediaSource(firstTimeline);
    ClippingMediaSource mediaSource =
        new ClippingMediaSource.Builder(fakeMediaSource)
            .setStartPositionUs(startUs)
            .setEndPositionUs(endUs)
            .setAllowDynamicClippingUpdates(allowDynamicUpdates)
            .setRelativeToDefaultPosition(fromDefaultPosition)
            .build();
    return getClippedTimelines(fakeMediaSource, mediaSource, additionalTimelines);
  }

  private static Timeline[] getClippedTimelines(
      FakeMediaSource fakeMediaSource,
      ClippingMediaSource clippingMediaSource,
      Timeline... additionalTimelines)
      throws IOException {
    MediaSourceTestRunner testRunner = new MediaSourceTestRunner(clippingMediaSource);
    Timeline[] clippedTimelines = new Timeline[additionalTimelines.length + 1];
    try {
      clippedTimelines[0] = testRunner.prepareSource();
      MediaPeriod mediaPeriod =
          testRunner.createPeriod(
              new MediaPeriodId(
                  clippedTimelines[0].getUidOfPeriod(/* periodIndex= */ 0),
                  /* windowSequenceNumber= */ 0));
      for (int i = 0; i < additionalTimelines.length; i++) {
        fakeMediaSource.setNewSourceInfo(additionalTimelines[i]);
        clippedTimelines[i + 1] = testRunner.assertTimelineChangeBlocking();
      }
      testRunner.releasePeriod(mediaPeriod);
      testRunner.releaseSource();
      fakeMediaSource.assertReleased();
      return clippedTimelines;
    } finally {
      testRunner.release();
    }
  }
}
