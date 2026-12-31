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
package androidx.media3.ui.leanback;

import static com.google.common.base.Preconditions.checkState;
import static com.google.common.truth.Truth.assertThat;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.os.Looper;
import androidx.leanback.media.PlaybackGlueHost;
import androidx.leanback.media.PlayerAdapter;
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

/** Tests for {@link LeanbackPlayerAdapter}. */
@RunWith(AndroidJUnit4.class)
public final class LeanbackPlayerAdapterTest {

  private LeanbackPlayerAdapter adapter;

  @After
  public void tearDown() {
    if (adapter != null) {
      adapter.onDetachedFromHost();
    }
  }

  @Test
  public void isPlaying_playbackSuppressionChanges_updatesAndNotifiesCallback() {
    Context context = ApplicationProvider.getApplicationContext();
    FakePlayer player =
        new FakePlayer.Builder()
            .setPlaylist(ImmutableList.of(new MediaItemData.Builder("uid").build()))
            .setPlayWhenReady(true)
            .setPlaybackState(Player.STATE_READY)
            .build();
    adapter = new LeanbackPlayerAdapter(context, player, /* updatePeriodMs= */ 1000);
    List<Boolean> notifiedIsPlayingStates = new ArrayList<>();
    adapter.setCallback(
        new PlayerAdapter.Callback() {
          @Override
          public void onPlayStateChanged(PlayerAdapter playerAdapter) {
            notifiedIsPlayingStates.add(playerAdapter.isPlaying());
          }
        });
    adapter.onAttachedToHost(new PlaybackGlueHost() {});
    checkState(adapter.isPlaying());

    player.setPlaybackSuppressionReason(
        Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS);
    shadowOf(Looper.getMainLooper()).idle();
    boolean isPlayingWhileSuppressed = adapter.isPlaying();
    player.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_NONE);
    shadowOf(Looper.getMainLooper()).idle();
    boolean isPlayingAfterUnsuppressed = adapter.isPlaying();

    assertThat(isPlayingWhileSuppressed).isFalse();
    assertThat(isPlayingAfterUnsuppressed).isTrue();
    assertThat(notifiedIsPlayingStates).containsExactly(true, false, true).inOrder();
  }

  @Test
  public void onPlayCompleted_suppressionChangesInEndedState_notInvokedAgain() {
    Context context = ApplicationProvider.getApplicationContext();
    FakePlayer player =
        new FakePlayer.Builder()
            .setPlaylist(ImmutableList.of(new MediaItemData.Builder("uid").build()))
            .setPlayWhenReady(true)
            .setPlaybackState(Player.STATE_ENDED)
            .build();
    player.setPlaybackSuppressionReason(
        Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS);
    shadowOf(Looper.getMainLooper()).idle();
    adapter = new LeanbackPlayerAdapter(context, player, /* updatePeriodMs= */ 1000);
    int[] playStateChangedCount = new int[1];
    int[] bufferingStateChangedCount = new int[1];
    int[] playCompletedCount = new int[1];
    adapter.setCallback(
        new PlayerAdapter.Callback() {
          @Override
          public void onPlayStateChanged(PlayerAdapter playerAdapter) {
            playStateChangedCount[0]++;
          }

          @Override
          public void onBufferingStateChanged(PlayerAdapter playerAdapter, boolean start) {
            bufferingStateChangedCount[0]++;
          }

          @Override
          public void onPlayCompleted(PlayerAdapter playerAdapter) {
            playCompletedCount[0]++;
          }
        });
    adapter.onAttachedToHost(new PlaybackGlueHost() {});
    checkState(playCompletedCount[0] == 1);
    checkState(bufferingStateChangedCount[0] == 1);
    checkState(playStateChangedCount[0] == 1);

    player.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_NONE);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(playStateChangedCount[0]).isEqualTo(2);
    assertThat(bufferingStateChangedCount[0]).isEqualTo(1);
    assertThat(playCompletedCount[0]).isEqualTo(1);
  }
}
