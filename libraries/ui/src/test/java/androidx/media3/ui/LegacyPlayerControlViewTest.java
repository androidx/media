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
package androidx.media3.ui;

import static androidx.media3.test.utils.FakeMultiPeriodLiveTimeline.AD_PERIOD_DURATION_MS;
import static androidx.media3.test.utils.FakeMultiPeriodLiveTimeline.PERIOD_DURATION_MS;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.truth.Truth.assertThat;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.content.Context;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import androidx.media3.common.ForwardingPlayer;
import androidx.media3.common.Player;
import androidx.media3.common.SimpleBasePlayer;
import androidx.media3.common.SimpleBasePlayer.MediaItemData;
import androidx.media3.common.Timeline;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeMultiPeriodLiveTimeline;
import androidx.media3.test.utils.FakePlayer;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.FakeTimeline.TimelineWindowDefinition;
import androidx.media3.test.utils.TestExoPlayerBuilder;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ActivityController;

/** Tests for {@link LegacyPlayerControlView}. */
@RunWith(AndroidJUnit4.class)
public final class LegacyPlayerControlViewTest {

  private final List<ActivityController<Activity>> activityControllers = new ArrayList<>();

  @After
  public void tearDown() {
    for (ActivityController<Activity> activityController : activityControllers) {
      activityController.destroy();
    }
    activityControllers.clear();
    shadowOf(Looper.getMainLooper()).idle();
  }

  @Test
  public void
      setPlayer_withMultiPeriodLiveTimelineWithAds_ignoresLivePostrollPlaceholdersInTimeBar() {
    LegacyPlayerControlView playerControlView =
        new LegacyPlayerControlView(ApplicationProvider.getApplicationContext());
    DefaultTimeBar timeBar = playerControlView.findViewById(R.id.exo_progress);
    Timeline timeline =
        new FakeMultiPeriodLiveTimeline(
            /* availabilityStartTimeMs= */ 0L,
            /* liveWindowDurationUs= */ 60_000_000L,
            /* nowUs= */ 60_000_000L,
            /* adSequencePattern= */ new boolean[] {false, true, true},
            /* periodDurationMsPattern= */ new long[] {
              PERIOD_DURATION_MS, AD_PERIOD_DURATION_MS, AD_PERIOD_DURATION_MS
            },
            /* isContentTimeline= */ false,
            /* populateAds= */ true,
            /* playedAds= */ false);
    Player player =
        new SimpleBasePlayer(Looper.getMainLooper()) {
          @Override
          protected State getState() {
            return new State.Builder()
                .setAvailableCommands(new Commands.Builder().add(COMMAND_GET_TIMELINE).build())
                .setPlaylist(timeline, Tracks.EMPTY, /* currentMetadata= */ null)
                .build();
          }
        };

    playerControlView.setPlayer(player);

    assertThat(timeBar.getAdGroupTimesMs()).asList().containsExactly(30_000L, 40_000L).inOrder();
    assertThat(timeBar.getPlayedAdGroups()).asList().containsExactly(false, false).inOrder();
  }

  @Test
  public void setPlayer_withMultiPeriodLiveTimelineWithoutAds_setsEmptyAdGroupTimesInTimeBar() {
    LegacyPlayerControlView playerControlView =
        new LegacyPlayerControlView(ApplicationProvider.getApplicationContext());
    DefaultTimeBar timeBar = playerControlView.findViewById(R.id.exo_progress);
    Timeline timeline =
        new FakeMultiPeriodLiveTimeline(
            /* availabilityStartTimeMs= */ 0L,
            /* liveWindowDurationUs= */ 60_000_000L,
            /* nowUs= */ 60_000_000L,
            /* adSequencePattern= */ new boolean[] {false, true, true},
            /* periodDurationMsPattern= */ new long[] {
              PERIOD_DURATION_MS, AD_PERIOD_DURATION_MS, AD_PERIOD_DURATION_MS
            },
            /* isContentTimeline= */ false,
            /* populateAds= */ false,
            /* playedAds= */ false);
    Player player =
        new SimpleBasePlayer(Looper.getMainLooper()) {
          @Override
          protected State getState() {
            return new State.Builder()
                .setAvailableCommands(new Commands.Builder().add(COMMAND_GET_TIMELINE).build())
                .setPlaylist(timeline, Tracks.EMPTY, /* currentMetadata= */ null)
                .build();
          }
        };

    playerControlView.setPlayer(player);

    assertThat(timeBar.getAdGroupTimesMs()).isEmpty();
    assertThat(timeBar.getPlayedAdGroups()).isEmpty();
  }

  @Test
  public void dispatchMediaKeyEvent_skipForward_seeksForward() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    try {
      FakeTimeline timeline =
          new FakeTimeline(
              new TimelineWindowDefinition.Builder().setUid(0).setDurationUs(60_000_000L).build(),
              new TimelineWindowDefinition.Builder().setUid(1).setDurationUs(60_000_000L).build());
      player.setMediaSource(new FakeMediaSource(timeline));
      player.prepare();
      advance(player).untilState(Player.STATE_READY);
      player.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 20_000L);
      LegacyPlayerControlView playerControlView = new LegacyPlayerControlView(context);
      playerControlView.setPlayer(player);

      boolean handled =
          playerControlView.dispatchMediaKeyEvent(
              new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD));

      assertThat(handled).isTrue();
      assertThat(player.getCurrentMediaItemIndex()).isEqualTo(0);
      assertThat(player.getCurrentPosition()).isEqualTo(20_000L + player.getSeekForwardIncrement());
    } finally {
      player.release();
    }
  }

  @Test
  public void dispatchMediaKeyEvent_skipBackward_seeksBack() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    try {
      FakeTimeline timeline =
          new FakeTimeline(
              new TimelineWindowDefinition.Builder().setUid(0).setDurationUs(60_000_000L).build(),
              new TimelineWindowDefinition.Builder().setUid(1).setDurationUs(60_000_000L).build());
      player.setMediaSource(new FakeMediaSource(timeline));
      player.prepare();
      advance(player).untilState(Player.STATE_READY);
      player.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 20_000L);
      LegacyPlayerControlView playerControlView = new LegacyPlayerControlView(context);
      playerControlView.setPlayer(player);

      boolean handled =
          playerControlView.dispatchMediaKeyEvent(
              new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD));

      assertThat(handled).isTrue();
      assertThat(player.getCurrentMediaItemIndex()).isEqualTo(1);
      assertThat(player.getCurrentPosition()).isEqualTo(20_000L - player.getSeekBackIncrement());
    } finally {
      player.release();
    }
  }

  @Test
  public void dispatchMediaKeyEvent_skipForwardCommandUnavailable_doesNotSeekForward() {
    Context context = ApplicationProvider.getApplicationContext();
    boolean[] seekForwardCalled = new boolean[1];
    Player player =
        new ForwardingPlayer(
            new SimpleBasePlayer(Looper.getMainLooper()) {
              @Override
              protected State getState() {
                return new State.Builder().setAvailableCommands(Commands.EMPTY).build();
              }
            }) {
          @Override
          public void seekForward() {
            seekForwardCalled[0] = true;
          }
        };
    LegacyPlayerControlView playerControlView = new LegacyPlayerControlView(context);
    playerControlView.setPlayer(player);

    boolean handled =
        playerControlView.dispatchMediaKeyEvent(
            new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD));

    assertThat(handled).isTrue();
    assertThat(seekForwardCalled[0]).isFalse();
  }

  @Test
  public void dispatchMediaKeyEvent_skipBackwardCommandUnavailable_doesNotSeekBack() {
    Context context = ApplicationProvider.getApplicationContext();
    boolean[] seekBackCalled = new boolean[1];
    Player player =
        new ForwardingPlayer(
            new SimpleBasePlayer(Looper.getMainLooper()) {
              @Override
              protected State getState() {
                return new State.Builder().setAvailableCommands(Commands.EMPTY).build();
              }
            }) {
          @Override
          public void seekBack() {
            seekBackCalled[0] = true;
          }
        };
    LegacyPlayerControlView playerControlView = new LegacyPlayerControlView(context);
    playerControlView.setPlayer(player);

    boolean handled =
        playerControlView.dispatchMediaKeyEvent(
            new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD));

    assertThat(handled).isTrue();
    assertThat(seekBackCalled[0]).isFalse();
  }

  @Test
  public void playPauseButton_playbackSuppressionChanges_updatesVisibility() {
    Activity activity = createActivity();
    LegacyPlayerControlView playerControlView = new LegacyPlayerControlView(activity);
    FakePlayer player =
        new FakePlayer.Builder()
            .setPlaylist(ImmutableList.of(new MediaItemData.Builder("uid").build()))
            .setPlayWhenReady(true)
            .setPlaybackState(Player.STATE_READY)
            .build();
    playerControlView.setPlayer(player);
    activity.setContentView(playerControlView);
    shadowOf(Looper.getMainLooper()).idle();
    View playButton = playerControlView.findViewById(R.id.exo_play);
    View pauseButton = playerControlView.findViewById(R.id.exo_pause);
    checkState(playButton.getVisibility() == View.GONE);
    checkState(pauseButton.getVisibility() == View.VISIBLE);

    player.setPlaybackSuppressionReason(
        Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS);
    shadowOf(Looper.getMainLooper()).idle();
    int suppressedPlayVisibility = playButton.getVisibility();
    int suppressedPauseVisibility = pauseButton.getVisibility();
    player.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_NONE);
    shadowOf(Looper.getMainLooper()).idle();
    int resumedPlayVisibility = playButton.getVisibility();
    int resumedPauseVisibility = pauseButton.getVisibility();

    assertThat(suppressedPlayVisibility).isEqualTo(View.VISIBLE);
    assertThat(suppressedPauseVisibility).isEqualTo(View.GONE);
    assertThat(resumedPlayVisibility).isEqualTo(View.GONE);
    assertThat(resumedPauseVisibility).isEqualTo(View.VISIBLE);
  }

  private Activity createActivity() {
    ActivityController<Activity> activityController =
        Robolectric.buildActivity(Activity.class).setup();
    activityControllers.add(activityController);
    return activityController.get();
  }
}
