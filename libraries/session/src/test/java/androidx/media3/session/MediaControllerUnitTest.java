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
package androidx.media3.session;

import static androidx.test.core.app.ApplicationProvider.getApplicationContext;
import static com.google.common.truth.Truth.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import android.content.Context;
import android.os.Looper;
import androidx.media3.common.AdPlaybackState;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Player;
import androidx.media3.common.SimpleBasePlayer;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.Tracks;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.shadows.ShadowLooper;

/** Unit tests for {@link MediaController}. */
@RunWith(AndroidJUnit4.class)
public final class MediaControllerUnitTest { // Avoid naming collision with session_current

  private static final Tracks VIDEO_TRACKS =
      new Tracks(
          ImmutableList.of(
              new Tracks.Group(
                  new TrackGroup(
                      new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build()),
                  /* adaptiveSupported= */ false,
                  /* trackSupport= */ new int[] {C.FORMAT_HANDLED},
                  /* trackSelected= */ new boolean[] {true})));

  @Test
  public void onTracksChanged_mediaItemTransitionWithEqualNonEmptyTracks_notifiesListener()
      throws Exception {
    SimpleBasePlayer.MediaItemData item0 =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid0")
            .setMediaItem(MediaItem.fromUri("http://example.com/0"))
            .setDurationUs(5_000_000)
            .setTracks(VIDEO_TRACKS)
            .build();
    SimpleBasePlayer.MediaItemData item1 =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid1")
            .setMediaItem(MediaItem.fromUri("http://example.com/1"))
            .setDurationUs(5_000_000)
            .setTracks(VIDEO_TRACKS)
            .build();
    TestSimpleBasePlayer player =
        new TestSimpleBasePlayer(
            new SimpleBasePlayer.State.Builder()
                .setAvailableCommands(new Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(ImmutableList.of(item0, item1))
                .setCurrentMediaItemIndex(0)
                .setContentPositionMs(5_000)
                .build());
    MediaSession session = createSession(player, "media_item_transition_equal_tracks");
    MediaController controller = createController(session);
    Player.Listener listener = mock(Player.Listener.class);
    controller.addListener(listener);

    player.updateState(
        player
            .getCurrentState()
            .buildUpon()
            .setCurrentMediaItemIndex(1)
            .setContentPositionMs(0)
            .build());
    ShadowLooper.idleMainLooper();

    verify(listener).onTracksChanged(controller.getCurrentTracks());
    controller.release();
    session.release();
  }

  @Test
  public void onTracksChanged_repeatingItemWithNonEmptyTracks_notifiesListener() throws Exception {
    SimpleBasePlayer.MediaItemData item0 =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid0")
            .setMediaItem(MediaItem.fromUri("http://example.com/0"))
            .setDurationUs(5_000_000)
            .setTracks(VIDEO_TRACKS)
            .build();
    TestSimpleBasePlayer player =
        new TestSimpleBasePlayer(
            new SimpleBasePlayer.State.Builder()
                .setAvailableCommands(new Player.Commands.Builder().addAllCommands().build())
                .setRepeatMode(Player.REPEAT_MODE_ONE)
                .setPlaylist(ImmutableList.of(item0))
                .setCurrentMediaItemIndex(0)
                .setContentPositionMs(5_000)
                .build());
    MediaSession session = createSession(player, "repeating_item_equal_tracks");
    MediaController controller = createController(session);
    Player.Listener listener = mock(Player.Listener.class);
    controller.addListener(listener);

    player.updateState(player.getCurrentState().buildUpon().setContentPositionMs(0).build());
    ShadowLooper.idleMainLooper();

    verify(listener).onTracksChanged(controller.getCurrentTracks());
    controller.release();
    session.release();
  }

  @Test
  public void onTracksChanged_multiPeriodTransitionWithEqualNonEmptyTracks_notifiesListener()
      throws Exception {
    SimpleBasePlayer.MediaItemData item =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "window0")
            .setMediaItem(MediaItem.fromUri("http://example.com/0"))
            .setPeriods(
                ImmutableList.of(
                    new SimpleBasePlayer.PeriodData.Builder(/* uid= */ "period0")
                        .setDurationUs(5_000_000)
                        .build(),
                    new SimpleBasePlayer.PeriodData.Builder(/* uid= */ "period1")
                        .setDurationUs(5_000_000)
                        .build()))
            .setTracks(VIDEO_TRACKS)
            .build();
    TestSimpleBasePlayer player =
        new TestSimpleBasePlayer(
            new SimpleBasePlayer.State.Builder()
                .setAvailableCommands(new Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(ImmutableList.of(item))
                .setCurrentMediaItemIndex(0)
                .setContentPositionMs(2_000)
                .build());
    MediaSession session = createSession(player, "multi_period_equal_tracks");
    MediaController controller = createController(session);
    Player.Listener listener = mock(Player.Listener.class);
    controller.addListener(listener);

    player.updateState(player.getCurrentState().buildUpon().setContentPositionMs(6_000).build());
    ShadowLooper.idleMainLooper();

    verify(listener).onTracksChanged(controller.getCurrentTracks());
    controller.release();
    session.release();
  }

  @Test
  public void onTracksChanged_adTransitionWithEqualNonEmptyTracks_notifiesListener()
      throws Exception {
    AdPlaybackState adPlaybackState =
        new AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 0)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 2)
            .withAdDurationsUs(/* adGroupIndex= */ 0, /* adDurationsUs...= */ 5_000_000, 5_000_000);
    SimpleBasePlayer.MediaItemData item =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "window0")
            .setMediaItem(MediaItem.fromUri("http://example.com/0"))
            .setPeriods(
                ImmutableList.of(
                    new SimpleBasePlayer.PeriodData.Builder(/* uid= */ "period0")
                        .setDurationUs(10_000_000)
                        .setAdPlaybackState(adPlaybackState)
                        .build()))
            .setTracks(VIDEO_TRACKS)
            .build();
    SimpleBasePlayer.State contentState =
        new SimpleBasePlayer.State.Builder()
            .setAvailableCommands(new Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(ImmutableList.of(item))
            .setCurrentMediaItemIndex(0)
            .setContentPositionMs(0)
            .build();
    TestSimpleBasePlayer player = new TestSimpleBasePlayer(contentState);
    MediaSession session = createSession(player, "ad_transition_equal_tracks");
    MediaController controller = createController(session);
    Player.Listener listener = mock(Player.Listener.class);
    controller.addListener(listener);

    player.updateState(
        contentState
            .buildUpon()
            .setCurrentAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
            .build());
    ShadowLooper.idleMainLooper();
    player.updateState(
        contentState
            .buildUpon()
            .setCurrentAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1)
            .build());
    ShadowLooper.idleMainLooper();
    player.updateState(contentState);
    ShadowLooper.idleMainLooper();

    verify(listener, times(3)).onTracksChanged(controller.getCurrentTracks());
    controller.release();
    session.release();
  }

  @Test
  public void seekToNextMediaItem_equalTracks_notifiesAfterSessionConfirmation() throws Exception {
    SimpleBasePlayer.MediaItemData item0 =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid0")
            .setMediaItem(MediaItem.fromUri("http://example.com/0"))
            .setDurationUs(5_000_000)
            .setTracks(VIDEO_TRACKS)
            .build();
    SimpleBasePlayer.MediaItemData item1 =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid1")
            .setMediaItem(MediaItem.fromUri("http://example.com/1"))
            .setDurationUs(5_000_000)
            .setTracks(VIDEO_TRACKS)
            .build();
    TestSimpleBasePlayer player =
        new TestSimpleBasePlayer(
            new SimpleBasePlayer.State.Builder()
                .setAvailableCommands(new Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(ImmutableList.of(item0, item1))
                .setCurrentMediaItemIndex(0)
                .setContentPositionMs(1_000)
                .build());
    MediaSession session = createSession(player, "controller_seek_equal_tracks");
    MediaController controller = createController(session);
    Player.Listener listener = mock(Player.Listener.class);
    controller.addListener(listener);

    controller.seekToNextMediaItem();
    // Should not fire prematurely during local masking before session confirms tracks.
    verify(listener, never()).onTracksChanged(any());

    ShadowLooper.idleMainLooper();

    assertThat(controller.getCurrentMediaItemIndex()).isEqualTo(1);
    verify(listener, times(1)).onTracksChanged(controller.getCurrentTracks());
    controller.release();
    session.release();
  }

  @Test
  public void onTracksChanged_samePeriodSeekWithNonEmptyTracks_doesNotNotifyListener()
      throws Exception {
    SimpleBasePlayer.MediaItemData item0 =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid0")
            .setMediaItem(MediaItem.fromUri("http://example.com/0"))
            .setDurationUs(10_000_000)
            .setTracks(VIDEO_TRACKS)
            .build();
    TestSimpleBasePlayer player =
        new TestSimpleBasePlayer(
            new SimpleBasePlayer.State.Builder()
                .setAvailableCommands(new Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(ImmutableList.of(item0))
                .setCurrentMediaItemIndex(0)
                .setContentPositionMs(1_000)
                .build());
    MediaSession session = createSession(player, "same_period_seek_tracks");
    MediaController controller = createController(session);
    Player.Listener listener = mock(Player.Listener.class);
    controller.addListener(listener);

    controller.seekTo(/* positionMs= */ 5_000);
    ShadowLooper.idleMainLooper();
    player.seekTo(/* positionMs= */ 7_000);
    ShadowLooper.idleMainLooper();

    verify(listener, never()).onTracksChanged(any());
    controller.release();
    session.release();
  }

  @Test
  public void onTracksChanged_removeNonCurrentMediaItemWithNonEmptyTracks_doesNotNotifyListener()
      throws Exception {
    SimpleBasePlayer.MediaItemData item0 =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid0")
            .setMediaItem(MediaItem.fromUri("http://example.com/0"))
            .setDurationUs(5_000_000)
            .setTracks(VIDEO_TRACKS)
            .build();
    SimpleBasePlayer.MediaItemData item1 =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid1")
            .setMediaItem(MediaItem.fromUri("http://example.com/1"))
            .setDurationUs(5_000_000)
            .setTracks(VIDEO_TRACKS)
            .build();
    TestSimpleBasePlayer player =
        new TestSimpleBasePlayer(
            new SimpleBasePlayer.State.Builder()
                .setAvailableCommands(new Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(ImmutableList.of(item0, item1))
                .setCurrentMediaItemIndex(1)
                .setContentPositionMs(1_000)
                .build());
    MediaSession session = createSession(player, "remove_non_current_item_tracks");
    MediaController controller = createController(session);
    Player.Listener listener = mock(Player.Listener.class);
    controller.addListener(listener);

    player.updateState(
        player
            .getCurrentState()
            .buildUpon()
            .setPlaylist(ImmutableList.of(item1))
            .setCurrentMediaItemIndex(0)
            .build());
    ShadowLooper.idleMainLooper();

    assertThat(controller.getCurrentMediaItemIndex()).isEqualTo(0);
    verify(listener, never()).onTracksChanged(any());
    controller.release();
    session.release();
  }

  @Test
  public void onTracksChanged_mediaItemTransitionWithEmptyTracks_doesNotNotifyListener()
      throws Exception {
    SimpleBasePlayer.MediaItemData item0 =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid0")
            .setMediaItem(MediaItem.fromUri("http://example.com/0"))
            .setDurationUs(5_000_000)
            .build();
    SimpleBasePlayer.MediaItemData item1 =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid1")
            .setMediaItem(MediaItem.fromUri("http://example.com/1"))
            .setDurationUs(5_000_000)
            .build();
    TestSimpleBasePlayer player =
        new TestSimpleBasePlayer(
            new SimpleBasePlayer.State.Builder()
                .setAvailableCommands(new Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(ImmutableList.of(item0, item1))
                .setCurrentMediaItemIndex(0)
                .setContentPositionMs(5_000)
                .build());
    MediaSession session = createSession(player, "media_item_transition_empty_tracks");
    MediaController controller = createController(session);
    Player.Listener listener = mock(Player.Listener.class);
    controller.addListener(listener);

    player.updateState(
        player
            .getCurrentState()
            .buildUpon()
            .setCurrentMediaItemIndex(1)
            .setContentPositionMs(0)
            .build());
    ShadowLooper.idleMainLooper();

    verify(listener, never()).onTracksChanged(any());
    controller.release();
    session.release();
  }

  @Test
  public void onTracksChanged_controllerAddMediaItemAfterRemove_doesNotNotifyListener()
      throws Exception {
    SimpleBasePlayer.MediaItemData item0 =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid0")
            .setMediaItem(MediaItem.fromUri("http://example.com/0"))
            .setDurationUs(5_000_000)
            .setTracks(VIDEO_TRACKS)
            .build();
    SimpleBasePlayer.MediaItemData item1 =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid1")
            .setMediaItem(MediaItem.fromUri("http://example.com/1"))
            .setDurationUs(5_000_000)
            .setTracks(VIDEO_TRACKS)
            .build();
    TestSimpleBasePlayer player =
        new TestSimpleBasePlayer(
            new SimpleBasePlayer.State.Builder()
                .setAvailableCommands(new Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(ImmutableList.of(item0, item1))
                .setCurrentMediaItemIndex(0)
                .setContentPositionMs(1_000)
                .build());
    MediaSession session = createSession(player, "controller_add_after_remove_tracks");
    MediaController controller = createController(session);
    // Store DISCONTINUITY_REASON_REMOVE on the session before attaching the listener.
    player.updateState(
        player
            .getCurrentState()
            .buildUpon()
            .setPlaylist(ImmutableList.of(item1))
            .setCurrentMediaItemIndex(0)
            .setContentPositionMs(0)
            .build());
    ShadowLooper.idleMainLooper();
    Player.Listener listener = mock(Player.Listener.class);
    controller.addListener(listener);

    controller.addMediaItem(MediaItem.fromUri("http://example.com/2"));
    ShadowLooper.idleMainLooper();

    assertThat(controller.getMediaItemCount()).isEqualTo(2);
    verify(listener, never()).onTracksChanged(any());
    controller.release();
    session.release();
  }

  @Test
  public void onTracksChanged_removeCurrentItemWithEqualNextMediaItem_notifiesListener()
      throws Exception {
    MediaItem sharedItem = MediaItem.fromUri("http://example.com/shared");
    SimpleBasePlayer.MediaItemData item0 =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid0")
            .setMediaItem(sharedItem)
            .setDurationUs(5_000_000)
            .setTracks(VIDEO_TRACKS)
            .build();
    SimpleBasePlayer.MediaItemData item1 =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid1")
            .setMediaItem(sharedItem)
            .setDurationUs(5_000_000)
            .setTracks(VIDEO_TRACKS)
            .build();
    TestSimpleBasePlayer player =
        new TestSimpleBasePlayer(
            new SimpleBasePlayer.State.Builder()
                .setAvailableCommands(new Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(ImmutableList.of(item0, item1))
                .setCurrentMediaItemIndex(0)
                .setContentPositionMs(1_000)
                .build());
    MediaSession session = createSession(player, "remove_current_equal_next_tracks");
    MediaController controller = createController(session);
    Player.Listener listener = mock(Player.Listener.class);
    controller.addListener(listener);

    player.updateState(
        player
            .getCurrentState()
            .buildUpon()
            .setPlaylist(ImmutableList.of(item1))
            .setCurrentMediaItemIndex(0)
            .setContentPositionMs(0)
            .build());
    ShadowLooper.idleMainLooper();

    verify(listener, times(1)).onTracksChanged(controller.getCurrentTracks());
    controller.release();
    session.release();
  }

  @Test
  public void onTracksChanged_inPlaceMediaItemUpdate_doesNotNotifyListener() throws Exception {
    MediaItem initialItem =
        new MediaItem.Builder()
            .setMediaId("0")
            .setUri("http://example.com/0")
            .setMediaMetadata(new MediaMetadata.Builder().setTitle("old").build())
            .build();
    MediaItem updatedItem =
        new MediaItem.Builder()
            .setMediaId("0")
            .setUri("http://example.com/0")
            .setMediaMetadata(new MediaMetadata.Builder().setTitle("new").build())
            .build();
    SimpleBasePlayer.MediaItemData initialData =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid0")
            .setMediaItem(initialItem)
            .setDurationUs(5_000_000)
            .setTracks(VIDEO_TRACKS)
            .build();
    SimpleBasePlayer.MediaItemData updatedData =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "uid0")
            .setMediaItem(updatedItem)
            .setDurationUs(5_000_000)
            .setTracks(VIDEO_TRACKS)
            .build();
    TestSimpleBasePlayer player =
        new TestSimpleBasePlayer(
            new SimpleBasePlayer.State.Builder()
                .setAvailableCommands(new Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(ImmutableList.of(initialData))
                .setCurrentMediaItemIndex(0)
                .setContentPositionMs(1_000)
                .build());
    MediaSession session = createSession(player, "in_place_media_item_update_tracks");
    MediaController controller = createController(session);
    Player.Listener listener = mock(Player.Listener.class);
    controller.addListener(listener);

    player.updateState(
        player.getCurrentState().buildUpon().setPlaylist(ImmutableList.of(updatedData)).build());
    ShadowLooper.idleMainLooper();

    assertThat(controller.getCurrentMediaItem()).isEqualTo(updatedItem);
    verify(listener, never()).onTracksChanged(any());
    controller.release();
    session.release();
  }

  @Test
  public void onTracksChanged_slidingMultiPeriodAdvance_notifiesListener() throws Exception {
    SimpleBasePlayer.PeriodData period0 =
        new SimpleBasePlayer.PeriodData.Builder(/* uid= */ "period0")
            .setDurationUs(5_000_000)
            .build();
    SimpleBasePlayer.PeriodData period1 =
        new SimpleBasePlayer.PeriodData.Builder(/* uid= */ "period1")
            .setDurationUs(5_000_000)
            .build();
    SimpleBasePlayer.MediaItemData initialWindow =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "window0")
            .setPeriods(ImmutableList.of(period0, period1))
            .setTracks(VIDEO_TRACKS)
            .build();
    SimpleBasePlayer.MediaItemData slidWindow =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "window0")
            .setPeriods(ImmutableList.of(period1))
            .setTracks(VIDEO_TRACKS)
            .build();
    TestSimpleBasePlayer player =
        new TestSimpleBasePlayer(
            new SimpleBasePlayer.State.Builder()
                .setAvailableCommands(new Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(ImmutableList.of(initialWindow))
                .setCurrentMediaItemIndex(0)
                .setContentPositionMs(4_000)
                .build());
    MediaSession session = createSession(player, "sliding_multi_period_advance_tracks");
    MediaController controller = createController(session);
    Player.Listener listener = mock(Player.Listener.class);
    controller.addListener(listener);

    player.updateState(
        player
            .getCurrentState()
            .buildUpon()
            .setPlaylist(ImmutableList.of(slidWindow))
            .setContentPositionMs(0)
            .build());
    ShadowLooper.idleMainLooper();

    assertThat(controller.getCurrentPeriodIndex()).isEqualTo(0);
    verify(listener, times(1)).onTracksChanged(controller.getCurrentTracks());
    controller.release();
    session.release();
  }

  @Test
  public void onTracksChanged_slidingMultiPeriodSamePeriodDiscontinuity_doesNotNotifyListener()
      throws Exception {
    SimpleBasePlayer.PeriodData period0 =
        new SimpleBasePlayer.PeriodData.Builder(/* uid= */ "period0")
            .setDurationUs(5_000_000)
            .build();
    SimpleBasePlayer.PeriodData period1 =
        new SimpleBasePlayer.PeriodData.Builder(/* uid= */ "period1")
            .setDurationUs(5_000_000)
            .build();
    SimpleBasePlayer.MediaItemData initialWindow =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "window0")
            .setPeriods(ImmutableList.of(period0, period1))
            .setTracks(VIDEO_TRACKS)
            .build();
    SimpleBasePlayer.MediaItemData slidWindow =
        new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "window0")
            .setPeriods(ImmutableList.of(period1))
            .setTracks(VIDEO_TRACKS)
            .build();
    TestSimpleBasePlayer player =
        new TestSimpleBasePlayer(
            new SimpleBasePlayer.State.Builder()
                .setAvailableCommands(new Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(ImmutableList.of(initialWindow))
                .setCurrentMediaItemIndex(0)
                .setContentPositionMs(6_000)
                .build());
    MediaSession session = createSession(player, "sliding_multi_period_same_period_tracks");
    MediaController controller = createController(session);
    Player.Listener listener = mock(Player.Listener.class);
    controller.addListener(listener);

    // Drop period0 and jump position within period1 so periodIndex shifts 1 -> 0 with the same UID.
    player.updateState(
        player
            .getCurrentState()
            .buildUpon()
            .setPlaylist(ImmutableList.of(slidWindow))
            .setContentPositionMs(3_000)
            .build());
    ShadowLooper.idleMainLooper();

    assertThat(controller.getCurrentPeriodIndex()).isEqualTo(0);
    verify(listener, never()).onTracksChanged(any());
    controller.release();
    session.release();
  }

  private static MediaSession createSession(Player player, String id) {
    Context context = getApplicationContext();
    return new MediaSession.Builder(context, player).setId(id).build();
  }

  private static MediaController createController(MediaSession session) throws Exception {
    Context context = getApplicationContext();
    ListenableFuture<MediaController> controllerFuture =
        new MediaController.Builder(context, session.getToken()).buildAsync();
    ShadowLooper.idleMainLooper();
    return controllerFuture.get();
  }

  private static final class TestSimpleBasePlayer extends SimpleBasePlayer {

    private State currentState;

    private TestSimpleBasePlayer(State initialState) {
      super(Looper.myLooper());
      this.currentState = initialState;
      invalidateState();
    }

    State getCurrentState() {
      return currentState;
    }

    void updateState(State newState) {
      this.currentState = newState;
      invalidateState();
    }

    @Override
    protected State getState() {
      return currentState;
    }

    @Override
    protected ListenableFuture<?> handleAddMediaItems(int index, List<MediaItem> mediaItems) {
      ImmutableList.Builder<SimpleBasePlayer.MediaItemData> newPlaylist = ImmutableList.builder();
      ImmutableList<SimpleBasePlayer.MediaItemData> oldPlaylist = currentState.getPlaylist();
      newPlaylist.addAll(oldPlaylist.subList(0, index));
      for (int i = 0; i < mediaItems.size(); i++) {
        newPlaylist.add(
            new SimpleBasePlayer.MediaItemData.Builder(/* uid= */ "added_" + index + "_" + i)
                .setMediaItem(mediaItems.get(i))
                .setDurationUs(5_000_000)
                .setTracks(VIDEO_TRACKS)
                .build());
      }
      newPlaylist.addAll(oldPlaylist.subList(index, oldPlaylist.size()));
      int currentMediaItemIndex = currentState.currentMediaItemIndex;
      if (currentMediaItemIndex != C.INDEX_UNSET && index <= currentMediaItemIndex) {
        currentMediaItemIndex += mediaItems.size();
      }
      currentState =
          currentState
              .buildUpon()
              .setPlaylist(newPlaylist.build())
              .setCurrentMediaItemIndex(currentMediaItemIndex)
              .build();
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSeek(
        int mediaItemIndex, long positionMs, @Player.Command int seekCommand) {
      currentState =
          currentState
              .buildUpon()
              .setCurrentMediaItemIndex(mediaItemIndex)
              .setContentPositionMs(positionMs == C.TIME_UNSET ? 0 : positionMs)
              .build();
      return Futures.immediateVoidFuture();
    }
  }
}
