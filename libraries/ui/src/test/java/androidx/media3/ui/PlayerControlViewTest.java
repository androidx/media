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
import android.app.Application;
import android.content.Context;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.PopupWindow;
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

/** Tests for {@link PlayerControlView}. */
@RunWith(AndroidJUnit4.class)
public final class PlayerControlViewTest {

  private final List<ActivityController<Activity>> activityControllers = new ArrayList<>();

  @After
  public void tearDown() {
    PopupWindow popupWindow =
        shadowOf((Application) ApplicationProvider.getApplicationContext()).getLatestPopupWindow();
    if (popupWindow != null && popupWindow.isShowing()) {
      popupWindow.dismiss();
    }
    for (ActivityController<Activity> activityController : activityControllers) {
      activityController.destroy();
    }
    activityControllers.clear();
    shadowOf(Looper.getMainLooper()).idle();
  }

  @Test
  public void
      setPlayer_withMultiPeriodLiveTimelineWithAds_ignoresLivePostrollPlaceholdersInTimeBar() {
    PlayerControlView playerControlView =
        new PlayerControlView(ApplicationProvider.getApplicationContext());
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
    PlayerControlView playerControlView =
        new PlayerControlView(ApplicationProvider.getApplicationContext());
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
  public void settingsButtonClick_withPadding_positionsSettingsWindowRelativeToAnchor() {
    Activity activity = createActivity();
    PlayerControlView playerControlView =
        createPlayerControlViewInActivity(activity, /* width= */ 300, /* height= */ 300);
    View settingsButton = playerControlView.findViewById(R.id.exo_settings);

    settingsButton.performClick();
    shadowOf(Looper.getMainLooper()).idle();

    PopupWindow settingsWindow =
        shadowOf((Application) ApplicationProvider.getApplicationContext()).getLatestPopupWindow();
    assertThat(settingsWindow).isNotNull();
    assertThat(settingsWindow.isShowing()).isTrue();
    WindowManager.LayoutParams layoutParams =
        (WindowManager.LayoutParams)
            settingsWindow.getContentView().getRootView().getLayoutParams();
    int[] anchorLocation = new int[2];
    settingsButton.getLocationInWindow(anchorLocation);
    int settingsWindowMargin =
        activity.getResources().getDimensionPixelSize(R.dimen.exo_settings_offset);
    assertThat(layoutParams.x + settingsWindow.getWidth())
        .isEqualTo(anchorLocation[0] + settingsButton.getWidth() - settingsWindowMargin);
    assertThat(layoutParams.y + settingsWindow.getHeight())
        .isEqualTo(anchorLocation[1] + settingsButton.getHeight() - settingsWindowMargin);
  }

  @Test
  public void onLayoutChange_withUpdatedPadding_updatesSettingsWindowPosition() {
    Activity activity = createActivity();
    PlayerControlView playerControlView =
        createPlayerControlViewInActivity(activity, /* width= */ 300, /* height= */ 300);
    View settingsButton = playerControlView.findViewById(R.id.exo_settings);
    settingsButton.performClick();
    shadowOf(Looper.getMainLooper()).idle();

    playerControlView.setPadding(/* left= */ 20, /* top= */ 20, /* right= */ 80, /* bottom= */ 50);
    playerControlView.measure(
        View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY));
    playerControlView.layout(0, 0, 300, 300);
    shadowOf(Looper.getMainLooper()).idle();

    PopupWindow settingsWindow =
        shadowOf((Application) ApplicationProvider.getApplicationContext()).getLatestPopupWindow();
    WindowManager.LayoutParams layoutParams =
        (WindowManager.LayoutParams)
            settingsWindow.getContentView().getRootView().getLayoutParams();
    int[] anchorLocation = new int[2];
    settingsButton.getLocationInWindow(anchorLocation);
    int settingsWindowMargin =
        activity.getResources().getDimensionPixelSize(R.dimen.exo_settings_offset);
    assertThat(layoutParams.x + settingsWindow.getWidth())
        .isEqualTo(anchorLocation[0] + settingsButton.getWidth() - settingsWindowMargin);
    assertThat(layoutParams.y + settingsWindow.getHeight())
        .isEqualTo(anchorLocation[1] + settingsButton.getHeight() - settingsWindowMargin);
  }

  @Test
  public void onLayoutChange_withUpdatedSize_updatesSettingsWindowPosition() {
    Activity activity = createActivity();
    PlayerControlView playerControlView =
        createPlayerControlViewInActivity(activity, /* width= */ 300, /* height= */ 300);
    View settingsButton = playerControlView.findViewById(R.id.exo_settings);
    settingsButton.performClick();
    shadowOf(Looper.getMainLooper()).idle();

    playerControlView.measure(
        View.MeasureSpec.makeMeasureSpec(250, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(250, View.MeasureSpec.EXACTLY));
    playerControlView.layout(0, 0, 250, 250);
    shadowOf(Looper.getMainLooper()).idle();

    PopupWindow settingsWindow =
        shadowOf((Application) ApplicationProvider.getApplicationContext()).getLatestPopupWindow();
    WindowManager.LayoutParams layoutParams =
        (WindowManager.LayoutParams)
            settingsWindow.getContentView().getRootView().getLayoutParams();
    int[] anchorLocation = new int[2];
    settingsButton.getLocationInWindow(anchorLocation);
    int settingsWindowMargin =
        activity.getResources().getDimensionPixelSize(R.dimen.exo_settings_offset);
    assertThat(layoutParams.x + settingsWindow.getWidth())
        .isEqualTo(anchorLocation[0] + settingsButton.getWidth() - settingsWindowMargin);
    assertThat(layoutParams.y + settingsWindow.getHeight())
        .isEqualTo(anchorLocation[1] + settingsButton.getHeight() - settingsWindowMargin);
  }

  @Test
  public void onLayoutChange_withPaddingExceedingDimensions_clampsSettingsWindowSizeToZero() {
    Activity activity = createActivity();
    PlayerControlView playerControlView =
        createPlayerControlViewInActivity(activity, /* width= */ 250, /* height= */ 250);
    View settingsButton = playerControlView.findViewById(R.id.exo_settings);
    settingsButton.performClick();
    shadowOf(Looper.getMainLooper()).idle();

    playerControlView.setPadding(
        /* left= */ 200, /* top= */ 200, /* right= */ 200, /* bottom= */ 200);
    playerControlView.measure(
        View.MeasureSpec.makeMeasureSpec(250, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(250, View.MeasureSpec.EXACTLY));
    playerControlView.layout(0, 0, 250, 250);
    shadowOf(Looper.getMainLooper()).idle();

    PopupWindow settingsWindow =
        shadowOf((Application) ApplicationProvider.getApplicationContext()).getLatestPopupWindow();
    assertThat(settingsWindow.getWidth()).isEqualTo(0);
    assertThat(settingsWindow.getHeight()).isEqualTo(0);
  }

  @Test
  public void timeBarScrubbing_withExoPlayer_togglesScrubbingModeAndSeeks() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    try {
      preparePlayer(player, /* durationUs= */ 10_000_000L);
      PlayerControlView playerControlView = new PlayerControlView(context);
      playerControlView.setTimeBarScrubbingEnabled(true);
      playerControlView.setPlayer(player);
      DefaultTimeBar timeBar = layoutTimeBar(playerControlView, /* width= */ 1000);
      float y = timeBar.getHeight() / 2f;

      assertThat(dispatchTouchEvent(timeBar, MotionEvent.ACTION_DOWN, /* x= */ 250f, y)).isTrue();
      long startPositionMs = player.getCurrentPosition();

      assertThat(player.isScrubbingModeEnabled()).isTrue();
      assertThat(startPositionMs).isGreaterThan(0L);

      assertThat(dispatchTouchEvent(timeBar, MotionEvent.ACTION_MOVE, /* x= */ 500f, y)).isTrue();
      long movedPositionMs = player.getCurrentPosition();

      assertThat(player.isScrubbingModeEnabled()).isTrue();
      assertThat(movedPositionMs).isEqualTo(5_000L);
      assertThat(movedPositionMs).isGreaterThan(startPositionMs);

      assertThat(dispatchTouchEvent(timeBar, MotionEvent.ACTION_UP, /* x= */ 500f, y)).isTrue();

      assertThat(player.isScrubbingModeEnabled()).isFalse();
      assertThat(player.getCurrentPosition()).isEqualTo(movedPositionMs);
    } finally {
      player.release();
    }
  }

  @Test
  public void timeBarScrubbing_withScrubbingDisabled_seeksOnlyOnRelease() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    try {
      preparePlayer(player, /* durationUs= */ 10_000_000L);
      PlayerControlView playerControlView = new PlayerControlView(context);
      playerControlView.setPlayer(player);
      DefaultTimeBar timeBar = layoutTimeBar(playerControlView, /* width= */ 1000);
      float y = timeBar.getHeight() / 2f;

      assertThat(dispatchTouchEvent(timeBar, MotionEvent.ACTION_DOWN, /* x= */ 250f, y)).isTrue();

      assertThat(player.isScrubbingModeEnabled()).isFalse();
      assertThat(player.getCurrentPosition()).isEqualTo(0L);

      assertThat(dispatchTouchEvent(timeBar, MotionEvent.ACTION_MOVE, /* x= */ 500f, y)).isTrue();

      assertThat(player.isScrubbingModeEnabled()).isFalse();
      assertThat(player.getCurrentPosition()).isEqualTo(0L);

      assertThat(dispatchTouchEvent(timeBar, MotionEvent.ACTION_UP, /* x= */ 500f, y)).isTrue();

      assertThat(player.isScrubbingModeEnabled()).isFalse();
      assertThat(player.getCurrentPosition()).isEqualTo(5_000L);
    } finally {
      player.release();
    }
  }

  @Test
  public void timeBarScrubbing_whenCanceled_disablesScrubbingModeWithoutAdditionalSeek()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    try {
      preparePlayer(player, /* durationUs= */ 10_000_000L);
      List<Long> seekPositionsMs = new ArrayList<>();
      player.addListener(
          new Player.Listener() {
            @Override
            public void onPositionDiscontinuity(
                Player.PositionInfo oldPosition,
                Player.PositionInfo newPosition,
                @Player.DiscontinuityReason int reason) {
              if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                seekPositionsMs.add(newPosition.positionMs);
              }
            }
          });
      PlayerControlView playerControlView = new PlayerControlView(context);
      playerControlView.setTimeBarScrubbingEnabled(true);
      playerControlView.setPlayer(player);
      DefaultTimeBar timeBar = layoutTimeBar(playerControlView, /* width= */ 1000);
      float y = timeBar.getHeight() / 2f;

      assertThat(dispatchTouchEvent(timeBar, MotionEvent.ACTION_DOWN, /* x= */ 250f, y)).isTrue();
      assertThat(dispatchTouchEvent(timeBar, MotionEvent.ACTION_MOVE, /* x= */ 500f, y)).isTrue();
      assertThat(player.isScrubbingModeEnabled()).isTrue();
      assertThat(seekPositionsMs).hasSize(2);
      assertThat(player.getCurrentPosition()).isEqualTo(5_000L);

      assertThat(dispatchTouchEvent(timeBar, MotionEvent.ACTION_CANCEL, /* x= */ 500f, y)).isTrue();

      assertThat(player.isScrubbingModeEnabled()).isFalse();
      assertThat(seekPositionsMs).hasSize(2);
    } finally {
      player.release();
    }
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
      PlayerControlView playerControlView = new PlayerControlView(context);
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
      PlayerControlView playerControlView = new PlayerControlView(context);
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
  public void playPauseButton_playbackSuppressionChanges_updatesButton() {
    Activity activity = createActivity();
    PlayerControlView playerControlView = new PlayerControlView(activity);
    FakePlayer player =
        new FakePlayer.Builder()
            .setPlaylist(ImmutableList.of(new MediaItemData.Builder("uid").build()))
            .setPlayWhenReady(true)
            .setPlaybackState(Player.STATE_READY)
            .build();
    playerControlView.setPlayer(player);
    activity.setContentView(playerControlView);
    shadowOf(Looper.getMainLooper()).idle();
    View playPauseButton = playerControlView.findViewById(R.id.exo_play_pause);
    checkState(
        activity
            .getString(R.string.exo_controls_pause_description)
            .equals(String.valueOf(playPauseButton.getContentDescription())));

    player.setPlaybackSuppressionReason(
        Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS);
    shadowOf(Looper.getMainLooper()).idle();
    String suppressedDescription = String.valueOf(playPauseButton.getContentDescription());
    player.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_NONE);
    shadowOf(Looper.getMainLooper()).idle();
    String resumedDescription = String.valueOf(playPauseButton.getContentDescription());

    assertThat(suppressedDescription)
        .isEqualTo(activity.getString(R.string.exo_controls_play_description));
    assertThat(resumedDescription)
        .isEqualTo(activity.getString(R.string.exo_controls_pause_description));
  }

  private static void preparePlayer(ExoPlayer player, long durationUs) throws Exception {
    FakeTimeline timeline =
        new FakeTimeline(new TimelineWindowDefinition.Builder().setDurationUs(durationUs).build());
    player.setMediaSource(new FakeMediaSource(timeline));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
  }

  private static DefaultTimeBar layoutTimeBar(PlayerControlView playerControlView, int width) {
    DefaultTimeBar timeBar = playerControlView.findViewById(R.id.exo_progress);
    timeBar.measure(
        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
    timeBar.layout(/* l= */ 0, /* t= */ 0, timeBar.getMeasuredWidth(), timeBar.getMeasuredHeight());
    return timeBar;
  }

  private static boolean dispatchTouchEvent(View view, int action, float x, float y) {
    MotionEvent event =
        MotionEvent.obtain(/* downTime= */ 0, /* eventTime= */ 0, action, x, y, /* metaState= */ 0);
    try {
      return view.onTouchEvent(event);
    } finally {
      event.recycle();
    }
  }

  private Activity createActivity() {
    ActivityController<Activity> activityController =
        Robolectric.buildActivity(Activity.class).setup();
    activityControllers.add(activityController);
    return activityController.get();
  }

  private static PlayerControlView createPlayerControlViewInActivity(
      Activity activity, int width, int height) {
    PlayerControlView playerControlView = new PlayerControlView(activity);
    playerControlView.setShowTimeoutMs(0);
    playerControlView.setPadding(/* left= */ 20, /* top= */ 20, /* right= */ 40, /* bottom= */ 30);
    Player player =
        new SimpleBasePlayer(Looper.getMainLooper()) {
          @Override
          protected State getState() {
            return new State.Builder()
                .setAvailableCommands(
                    new Commands.Builder().add(COMMAND_SET_SPEED_AND_PITCH).build())
                .build();
          }
        };
    playerControlView.setPlayer(player);
    activity.setContentView(playerControlView, new ViewGroup.LayoutParams(width, height));
    playerControlView.measure(
        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
    playerControlView.layout(0, 0, width, height);
    shadowOf(Looper.getMainLooper()).idle();
    return playerControlView;
  }
}
