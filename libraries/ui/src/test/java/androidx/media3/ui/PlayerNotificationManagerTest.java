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

import static com.google.common.base.Preconditions.checkState;
import static com.google.common.truth.Truth.assertThat;
import static org.robolectric.Shadows.shadowOf;

import android.app.Notification;
import android.content.Context;
import android.os.Looper;
import androidx.media3.common.Player;
import androidx.media3.common.SimpleBasePlayer.MediaItemData;
import androidx.media3.test.utils.FakePlayer;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Tests for {@link PlayerNotificationManager}. */
@RunWith(AndroidJUnit4.class)
public final class PlayerNotificationManagerTest {

  private PlayerNotificationManager notificationManager;

  @After
  public void tearDown() {
    if (notificationManager != null) {
      notificationManager.setPlayer(null);
      shadowOf(Looper.getMainLooper()).idle();
    }
  }

  @Test
  public void notification_playbackSuppressionChangesInBuffering_updatesAction() {
    Context context = ApplicationProvider.getApplicationContext();
    List<ImmutableList<String>> postedActionTitles = new ArrayList<>();
    notificationManager =
        new PlayerNotificationManager.Builder(
                context, /* notificationId= */ 1, /* channelId= */ "channel_id")
            .setNotificationListener(
                new PlayerNotificationManager.NotificationListener() {
                  @Override
                  public void onNotificationPosted(
                      int notificationId, Notification notification, boolean ongoing) {
                    ImmutableList.Builder<String> titles = ImmutableList.builder();
                    if (notification.actions != null) {
                      for (Notification.Action action : notification.actions) {
                        titles.add(String.valueOf(action.title));
                      }
                    }
                    postedActionTitles.add(titles.build());
                  }
                })
            .build();
    FakePlayer player =
        new FakePlayer.Builder()
            .setPlaylist(ImmutableList.of(new MediaItemData.Builder("uid").build()))
            .setPlayWhenReady(true)
            .setPlaybackState(Player.STATE_BUFFERING)
            .build();
    player.removeCommands(Player.COMMAND_SEEK_TO_PREVIOUS);
    notificationManager.setPlayer(player);
    shadowOf(Looper.getMainLooper()).idle();
    String pauseTitle = context.getString(R.string.exo_controls_pause_description);
    String playTitle = context.getString(R.string.exo_controls_play_description);
    checkState(postedActionTitles.equals(ImmutableList.of(ImmutableList.of(pauseTitle))));

    player.setPlaybackSuppressionReason(
        Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS);
    shadowOf(Looper.getMainLooper()).idle();
    player.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_NONE);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(postedActionTitles)
        .containsExactly(
            ImmutableList.of(pauseTitle), ImmutableList.of(playTitle), ImmutableList.of(pauseTitle))
        .inOrder();
  }
}
