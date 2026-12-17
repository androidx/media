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
package androidx.media3.exoplayer;

import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static com.google.common.truth.Truth.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import androidx.media3.common.Flags;
import androidx.media3.common.Player;
import androidx.media3.common.Player.Listener;
import androidx.media3.test.utils.ExoPlayerTestRunner;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.TestExoPlayerBuilder;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.shadows.ShadowApplication;

/** Unit tests for audio becoming noisy handling in {@link ExoPlayer}. */
@RunWith(AndroidJUnit4.class)
public final class ExoPlayerAudioBecomingNoisyTest {

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  private Context context;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
  }

  @Test
  public void becomingNoisy_handlingDisabledWhilePlaying_isIgnored() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();

    boolean hasRegisteredReceiver = hasRegisteredBecomingNoisyReceiver(context);
    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyAfterBroadcast = player.getPlayWhenReady();
    player.release();

    assertThat(hasRegisteredReceiver).isFalse();
    assertThat(playWhenReadyAfterBroadcast).isTrue();
  }

  @Test
  public void becomingNoisy_handlingEnabledWhilePlaying_pausesAndUnregisters() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    Listener listener = mock(Listener.class);
    player.addListener(listener);
    player.setHandleAudioBecomingNoisy(true);
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();

    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyAfterBroadcast = player.getPlayWhenReady();
    boolean registeredAfterBroadcast = hasRegisteredBecomingNoisyReceiver(context);
    player.release();

    assertThat(playWhenReadyAfterBroadcast).isFalse();
    assertThat(registeredAfterBroadcast).isFalse();
    verify(listener)
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY);
  }

  @Test
  public void becomingNoisy_whenIdleWithPlayWhenReady_isIgnored() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setHandleAudioBecomingNoisy(true);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();

    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyAfterBroadcast = player.getPlayWhenReady();
    boolean hasRegisteredReceiver = hasRegisteredBecomingNoisyReceiver(context);
    player.release();

    assertThat(playWhenReadyAfterBroadcast).isTrue();
    assertThat(hasRegisteredReceiver).isFalse();
  }

  @Test
  public void becomingNoisy_builderEnabled_registersAndPausesOnlyWhenPlaying() throws Exception {
    ExoPlayer player =
        new ExoPlayer.Builder(context)
            .setHandleAudioBecomingNoisy(true)
            .setClock(new FakeClock(/* isAutoAdvancing= */ true))
            .build();
    Listener listener = mock(Listener.class);
    player.addListener(listener);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean registeredAfterBuild = hasRegisteredBecomingNoisyReceiver(context);

    player.setMediaSource(new FakeMediaSource(/* timeline= */ null));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_BUFFERING);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean registeredWhileBuffering = hasRegisteredBecomingNoisyReceiver(context);
    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyAfterBroadcast = player.getPlayWhenReady();
    boolean registeredAfterBroadcast = hasRegisteredBecomingNoisyReceiver(context);
    player.release();

    assertThat(registeredAfterBuild).isFalse();
    assertThat(registeredWhileBuffering).isTrue();
    assertThat(playWhenReadyAfterBroadcast).isFalse();
    assertThat(registeredAfterBroadcast).isFalse();
    verify(listener)
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY);
  }

  @Test
  public void becomingNoisy_whenPausedInReadyState_isIgnored() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setHandleAudioBecomingNoisy(true);
    Listener listener = mock(Listener.class);
    player.addListener(listener);
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    player.pause();
    advance(player).untilPendingCommandsAreFullyHandled();

    deliverBecomingNoisyBroadcast(player);
    player.release();

    verify(listener, never())
        .onPlayWhenReadyChanged(
            anyBoolean(), eq(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY));
  }

  @Test
  public void becomingNoisy_whenEndedWithPlayWhenReady_isIgnored() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setHandleAudioBecomingNoisy(true);
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyAfterBroadcast = player.getPlayWhenReady();
    player.release();

    assertThat(playWhenReadyAfterBroadcast).isTrue();
  }

  @Test
  public void becomingNoisy_afterStopWithPlayWhenReady_isIgnored() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setHandleAudioBecomingNoisy(true);
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    player.stop();
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean registeredAfterStop = hasRegisteredBecomingNoisyReceiver(context);

    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyAfterBroadcast = player.getPlayWhenReady();
    player.release();

    assertThat(registeredAfterStop).isFalse();
    assertThat(playWhenReadyAfterBroadcast).isTrue();
  }

  @Test
  public void becomingNoisy_whenSuppressedWithPlayWhenReady_pauses() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setHandleAudioBecomingNoisy(true);
    Listener listener = mock(Listener.class);
    player.addListener(listener);
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.setScrubbingModeEnabled(true);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    int suppressionReasonBeforeBroadcast = player.getPlaybackSuppressionReason();

    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyAfterBroadcast = player.getPlayWhenReady();
    player.release();

    assertThat(suppressionReasonBeforeBroadcast)
        .isEqualTo(Player.PLAYBACK_SUPPRESSION_REASON_SCRUBBING);
    assertThat(playWhenReadyAfterBroadcast).isFalse();
    verify(listener)
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY);
  }

  @Test
  public void setHandleAudioBecomingNoisy_trueWhilePlaying_pausesOnBroadcast() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();

    player.setHandleAudioBecomingNoisy(true);
    advance(player).untilPendingCommandsAreFullyHandled();
    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyAfterBroadcast = player.getPlayWhenReady();
    player.release();

    assertThat(playWhenReadyAfterBroadcast).isFalse();
  }

  @Test
  public void setHandleAudioBecomingNoisy_falseWhilePlaying_ignoresBroadcast() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setHandleAudioBecomingNoisy(true);
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();

    player.setHandleAudioBecomingNoisy(false);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean hasRegisteredReceiver = hasRegisteredBecomingNoisyReceiver(context);
    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyAfterBroadcast = player.getPlayWhenReady();
    player.release();

    assertThat(hasRegisteredReceiver).isFalse();
    assertThat(playWhenReadyAfterBroadcast).isTrue();
  }

  @Test
  public void becomingNoisy_afterReplayingFromEnded_pausesPlayback() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setHandleAudioBecomingNoisy(true);
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    player.play();
    advance(player).untilState(Player.STATE_ENDED);

    player.seekToDefaultPosition();
    advance(player).untilState(Player.STATE_READY);
    advance(player).untilPendingCommandsAreFullyHandled();
    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyAfterBroadcast = player.getPlayWhenReady();
    player.release();

    assertThat(playWhenReadyAfterBroadcast).isFalse();
  }

  @Test
  public void becomingNoisy_receiverLifecycle_registeredOnlyWhenPlaying() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setHandleAudioBecomingNoisy(true);
    advance(player).untilPendingCommandsAreFullyHandled();

    boolean registeredWhileIdle = hasRegisteredBecomingNoisyReceiver(context);
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean registeredWhilePausedReady = hasRegisteredBecomingNoisyReceiver(context);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean registeredWhilePlaying = hasRegisteredBecomingNoisyReceiver(context);
    player.pause();
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean registeredAfterPause = hasRegisteredBecomingNoisyReceiver(context);
    player.play();
    advance(player).untilState(Player.STATE_ENDED);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean registeredWhenEnded = hasRegisteredBecomingNoisyReceiver(context);
    player.seekToDefaultPosition();
    advance(player).untilState(Player.STATE_READY);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean registeredAfterReplay = hasRegisteredBecomingNoisyReceiver(context);
    player.release();
    boolean registeredAfterRelease = hasRegisteredBecomingNoisyReceiver(context);

    assertThat(registeredWhileIdle).isFalse();
    assertThat(registeredWhilePausedReady).isFalse();
    assertThat(registeredWhilePlaying).isTrue();
    assertThat(registeredAfterPause).isFalse();
    assertThat(registeredWhenEnded).isFalse();
    assertThat(registeredAfterReplay).isTrue();
    assertThat(registeredAfterRelease).isFalse();
  }

  @Test
  public void becomingNoisy_setVolumeZeroWhilePlaying_unregistersAndIgnores() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    Listener listener = mock(Listener.class);
    player.addListener(listener);
    player.setHandleAudioBecomingNoisy(true);
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();

    player.setVolume(0f);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean registeredWhenMuted = hasRegisteredBecomingNoisyReceiver(context);
    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyAfterBroadcast = player.getPlayWhenReady();
    player.release();

    assertThat(registeredWhenMuted).isFalse();
    assertThat(playWhenReadyAfterBroadcast).isTrue();
    verify(listener, never())
        .onPlayWhenReadyChanged(
            anyBoolean(), eq(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY));
  }

  @Test
  public void becomingNoisy_setVolumeNonZeroAfterZero_registersAndPauses() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    player.setHandleAudioBecomingNoisy(true);
    player.setVolume(0f);
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean registeredWhileMuted = hasRegisteredBecomingNoisyReceiver(context);

    player.setVolume(0.5f);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean registeredAfterUnmute = hasRegisteredBecomingNoisyReceiver(context);
    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyAfterBroadcast = player.getPlayWhenReady();
    player.release();

    assertThat(registeredWhileMuted).isFalse();
    assertThat(registeredAfterUnmute).isTrue();
    assertThat(playWhenReadyAfterBroadcast).isFalse();
  }

  @Test
  public void becomingNoisy_muteAndUnmuteWhilePlaying_updatesHandling() throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    Listener listener = mock(Listener.class);
    player.addListener(listener);
    player.setHandleAudioBecomingNoisy(true);
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();

    player.mute();
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean registeredWhenMuted = hasRegisteredBecomingNoisyReceiver(context);
    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyWhenMuted = player.getPlayWhenReady();
    player.unmute();
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean registeredAfterUnmute = hasRegisteredBecomingNoisyReceiver(context);
    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyAfterUnmute = player.getPlayWhenReady();
    player.release();

    assertThat(registeredWhenMuted).isFalse();
    assertThat(playWhenReadyWhenMuted).isTrue();
    assertThat(registeredAfterUnmute).isTrue();
    assertThat(playWhenReadyAfterUnmute).isFalse();
    verify(listener)
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY);
  }

  @Test
  public void becomingNoisy_flagDisabledWhenMuted_pausesPlayback() throws Exception {
    Flags.disableFlag(Flags.FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING);
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    Listener listener = mock(Listener.class);
    player.addListener(listener);
    player.setHandleAudioBecomingNoisy(true);
    player.setMediaSource(
        new FakeMediaSource(new FakeTimeline(), ExoPlayerTestRunner.VIDEO_FORMAT));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.play();
    player.mute();
    advance(player).untilPendingCommandsAreFullyHandled();

    boolean registeredWhenMuted = hasRegisteredBecomingNoisyReceiver(context);
    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyAfterBroadcast = player.getPlayWhenReady();
    player.release();

    assertThat(registeredWhenMuted).isTrue();
    assertThat(playWhenReadyAfterBroadcast).isFalse();
    verify(listener)
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY);
  }

  @Test
  public void becomingNoisy_flagDisabledWhenIdle_pausesPlayback() throws Exception {
    Flags.disableFlag(Flags.FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING);
    ExoPlayer player =
        new ExoPlayer.Builder(context)
            .setHandleAudioBecomingNoisy(true)
            .setClock(new FakeClock(/* isAutoAdvancing= */ true))
            .build();
    Listener listener = mock(Listener.class);
    player.addListener(listener);
    advance(player).untilPendingCommandsAreFullyHandled();
    boolean registeredAfterBuild = hasRegisteredBecomingNoisyReceiver(context);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();

    deliverBecomingNoisyBroadcast(player);
    boolean playWhenReadyAfterBroadcast = player.getPlayWhenReady();
    boolean registeredAfterBroadcast = hasRegisteredBecomingNoisyReceiver(context);
    player.release();

    assertThat(registeredAfterBuild).isTrue();
    assertThat(playWhenReadyAfterBroadcast).isFalse();
    assertThat(registeredAfterBroadcast).isTrue();
    verify(listener)
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY);
  }

  private void deliverBecomingNoisyBroadcast(ExoPlayer player) throws Exception {
    context.sendBroadcast(new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
    // Run the broadcast delivery (which posts AudioBecomingNoisyManager's callback at delay 0 on
    // the player's Clock), then wait for that callback and any resulting player commands to finish
    // without letting FakeClock auto-advance playback time.
    advance(player).untilPendingCommandsAreFullyHandled();
    advance(player).untilPendingCommandsAreFullyHandled();
  }

  private static boolean hasRegisteredBecomingNoisyReceiver(Context context) {
    for (ShadowApplication.Wrapper wrapper :
        shadowOf((Application) context.getApplicationContext()).getRegisteredReceivers()) {
      if (wrapper.getIntentFilter().hasAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)) {
        return true;
      }
    }
    return false;
  }
}
