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
package androidx.media3.common;

import static androidx.media3.common.Player.COMMAND_ADJUST_DEVICE_VOLUME;
import static androidx.media3.common.Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS;
import static androidx.media3.common.Player.COMMAND_CHANGE_MEDIA_ITEMS;
import static androidx.media3.common.Player.COMMAND_GET_AUDIO_ATTRIBUTES;
import static androidx.media3.common.Player.COMMAND_GET_CURRENT_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_GET_DEVICE_VOLUME;
import static androidx.media3.common.Player.COMMAND_GET_METADATA;
import static androidx.media3.common.Player.COMMAND_GET_TEXT;
import static androidx.media3.common.Player.COMMAND_GET_TIMELINE;
import static androidx.media3.common.Player.COMMAND_GET_TRACKS;
import static androidx.media3.common.Player.COMMAND_GET_VOLUME;
import static androidx.media3.common.Player.COMMAND_PLAY_PAUSE;
import static androidx.media3.common.Player.COMMAND_PREPARE;
import static androidx.media3.common.Player.COMMAND_RELEASE;
import static androidx.media3.common.Player.COMMAND_SEEK_BACK;
import static androidx.media3.common.Player.COMMAND_SEEK_FORWARD;
import static androidx.media3.common.Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_DEFAULT_POSITION;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS;
import static androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_SET_AUDIO_ATTRIBUTES;
import static androidx.media3.common.Player.COMMAND_SET_DEVICE_VOLUME;
import static androidx.media3.common.Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS;
import static androidx.media3.common.Player.COMMAND_SET_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_SET_PLAYLIST_METADATA;
import static androidx.media3.common.Player.COMMAND_SET_REPEAT_MODE;
import static androidx.media3.common.Player.COMMAND_SET_SHUFFLE_MODE;
import static androidx.media3.common.Player.COMMAND_SET_SPEED_AND_PITCH;
import static androidx.media3.common.Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS;
import static androidx.media3.common.Player.COMMAND_SET_VIDEO_SURFACE;
import static androidx.media3.common.Player.COMMAND_SET_VOLUME;
import static androidx.media3.common.Player.COMMAND_STOP;
import static androidx.media3.test.utils.TestUtil.getPublicOverridableMethods;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import android.os.Looper;
import androidx.media3.common.SimpleBasePlayer.MediaItemData;
import androidx.media3.common.SimpleBasePlayer.PeriodData;
import androidx.media3.common.SimpleBasePlayer.State;
import androidx.media3.test.utils.FakePlayer;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.shadows.ShadowLooper;

/** Unit tests for {@link CommandCheckingForwardingPlayer}. */
@RunWith(AndroidJUnit4.class)
public class CommandCheckingForwardingPlayerTest {

  private static final ImmutableList<Function<Player, @Nullable Object>> UNGUARDED_GETTERS =
      ImmutableList.of(
          Player::getApplicationLooper,
          p -> p.isCommandAvailable(COMMAND_PLAY_PAUSE),
          Player::canAdvertiseSession,
          Player::getAvailableCommands,
          Player::getPlaybackState,
          Player::getPlaybackSuppressionReason,
          Player::isPlaying,
          Player::getPlayerError,
          Player::getPlayWhenReady,
          Player::getRepeatMode,
          Player::getShuffleModeEnabled,
          Player::isLoading,
          Player::getSeekBackIncrement,
          Player::getSeekForwardIncrement,
          Player::getMaxSeekToPreviousPosition,
          Player::getPlaybackParameters,
          Player::getTrackSelectionParameters,
          Player::getCurrentManifest,
          Player::getBufferedPercentage,
          Player::getAudioSessionId,
          Player::getVideoSize,
          Player::getSurfaceSize,
          Player::getDeviceInfo);

  @SuppressWarnings("deprecation") // Testing deprecated commands and methods.
  private static final ImmutableList<CommandGatedCall> COMMAND_GATED_CALLS =
      ImmutableList.of(
          commandGatedCall(
              COMMAND_CHANGE_MEDIA_ITEMS, p -> p.setMediaItems(ImmutableList.of(MediaItem.EMPTY))),
          commandGatedCall(
              COMMAND_CHANGE_MEDIA_ITEMS,
              p -> p.setMediaItems(ImmutableList.of(MediaItem.EMPTY), /* resetPosition= */ true)),
          commandGatedCall(
              COMMAND_CHANGE_MEDIA_ITEMS,
              p ->
                  p.setMediaItems(
                      ImmutableList.of(MediaItem.EMPTY),
                      /* startIndex= */ 0,
                      /* startPositionMs= */ 0L)),
          commandGatedCall(COMMAND_SET_MEDIA_ITEM, p -> p.setMediaItem(MediaItem.EMPTY)),
          commandGatedCall(
              COMMAND_SET_MEDIA_ITEM,
              p -> p.setMediaItem(MediaItem.EMPTY, /* startPositionMs= */ 1_000L)),
          commandGatedCall(
              COMMAND_SET_MEDIA_ITEM,
              p -> p.setMediaItem(MediaItem.EMPTY, /* resetPosition= */ true)),
          commandGatedCall(COMMAND_CHANGE_MEDIA_ITEMS, p -> p.addMediaItem(MediaItem.EMPTY)),
          commandGatedCall(
              COMMAND_CHANGE_MEDIA_ITEMS, p -> p.addMediaItem(/* index= */ 0, MediaItem.EMPTY)),
          commandGatedCall(
              COMMAND_CHANGE_MEDIA_ITEMS, p -> p.addMediaItems(ImmutableList.of(MediaItem.EMPTY))),
          commandGatedCall(
              COMMAND_CHANGE_MEDIA_ITEMS,
              p -> p.addMediaItems(/* index= */ 0, ImmutableList.of(MediaItem.EMPTY))),
          commandGatedCall(
              COMMAND_CHANGE_MEDIA_ITEMS,
              p -> p.moveMediaItem(/* currentIndex= */ 0, /* newIndex= */ 0)),
          commandGatedCall(
              COMMAND_CHANGE_MEDIA_ITEMS,
              p -> p.moveMediaItems(/* fromIndex= */ 0, /* toIndex= */ 1, /* newIndex= */ 0)),
          commandGatedCall(
              COMMAND_CHANGE_MEDIA_ITEMS, p -> p.replaceMediaItem(/* index= */ 0, MediaItem.EMPTY)),
          commandGatedCall(
              COMMAND_CHANGE_MEDIA_ITEMS,
              p ->
                  p.replaceMediaItems(
                      /* fromIndex= */ 0, /* toIndex= */ 1, ImmutableList.of(MediaItem.EMPTY))),
          commandGatedCall(COMMAND_CHANGE_MEDIA_ITEMS, p -> p.removeMediaItem(/* index= */ 0)),
          commandGatedCall(
              COMMAND_CHANGE_MEDIA_ITEMS,
              p -> p.removeMediaItems(/* fromIndex= */ 0, /* toIndex= */ 1)),
          commandGatedCall(COMMAND_CHANGE_MEDIA_ITEMS, Player::clearMediaItems),
          commandGatedCall(COMMAND_PREPARE, Player::prepare),
          commandGatedCall(COMMAND_PLAY_PAUSE, Player::play),
          commandGatedCall(COMMAND_PLAY_PAUSE, Player::pause),
          commandGatedCall(COMMAND_PLAY_PAUSE, p -> p.setPlayWhenReady(true)),
          commandGatedCall(COMMAND_SET_REPEAT_MODE, p -> p.setRepeatMode(Player.REPEAT_MODE_ALL)),
          commandGatedCall(COMMAND_SET_SHUFFLE_MODE, p -> p.setShuffleModeEnabled(true)),
          commandGatedCall(COMMAND_SEEK_TO_DEFAULT_POSITION, Player::seekToDefaultPosition),
          commandGatedCall(
              COMMAND_SEEK_TO_MEDIA_ITEM, p -> p.seekToDefaultPosition(/* mediaItemIndex= */ 0)),
          commandGatedCall(
              COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, p -> p.seekTo(/* positionMs= */ 1_000L)),
          commandGatedCall(
              COMMAND_SEEK_TO_MEDIA_ITEM,
              p -> p.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 1_000L)),
          commandGatedCall(COMMAND_SEEK_BACK, Player::seekBack),
          commandGatedCall(COMMAND_SEEK_FORWARD, Player::seekForward),
          commandGatedGetter(COMMAND_GET_TIMELINE, Player::hasPreviousMediaItem),
          commandGatedCall(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player::seekToPreviousMediaItem),
          commandGatedCall(COMMAND_SEEK_TO_PREVIOUS, Player::seekToPrevious),
          commandGatedGetter(COMMAND_GET_TIMELINE, Player::hasNextMediaItem),
          commandGatedCall(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player::seekToNextMediaItem),
          commandGatedCall(COMMAND_SEEK_TO_NEXT, Player::seekToNext),
          commandGatedCall(
              COMMAND_SET_SPEED_AND_PITCH,
              p -> p.setPlaybackParameters(PlaybackParameters.DEFAULT)),
          commandGatedCall(COMMAND_SET_SPEED_AND_PITCH, p -> p.setPlaybackSpeed(1.5f)),
          commandGatedCall(COMMAND_STOP, Player::stop),
          commandGatedCall(COMMAND_RELEASE, Player::release),
          commandGatedGetter(COMMAND_GET_TRACKS, Player::getCurrentTracks),
          commandGatedCall(
              COMMAND_SET_TRACK_SELECTION_PARAMETERS,
              p -> p.setTrackSelectionParameters(TrackSelectionParameters.DEFAULT)),
          commandGatedGetter(COMMAND_GET_METADATA, Player::getMediaMetadata),
          commandGatedGetter(COMMAND_GET_METADATA, Player::getPlaylistMetadata),
          commandGatedCall(
              COMMAND_SET_PLAYLIST_METADATA, p -> p.setPlaylistMetadata(MediaMetadata.EMPTY)),
          commandGatedGetter(COMMAND_GET_TIMELINE, Player::getCurrentTimeline),
          commandGatedGetter(COMMAND_GET_TIMELINE, Player::getCurrentPeriodIndex),
          commandGatedGetter(COMMAND_GET_TIMELINE, Player::getCurrentWindowIndex),
          commandGatedGetter(COMMAND_GET_TIMELINE, Player::getCurrentMediaItemIndex),
          commandGatedGetter(COMMAND_GET_TIMELINE, Player::getNextMediaItemIndex),
          commandGatedGetter(COMMAND_GET_TIMELINE, Player::getPreviousWindowIndex),
          commandGatedGetter(COMMAND_GET_TIMELINE, Player::getPreviousMediaItemIndex),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::getCurrentMediaItem),
          commandGatedGetter(COMMAND_GET_TIMELINE, Player::getMediaItemCount),
          commandGatedGetter(COMMAND_GET_TIMELINE, p -> p.getMediaItemAt(/* index= */ 0)),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::getDuration),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::getCurrentPosition),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::getBufferedPosition),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::getTotalBufferedDuration),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::isCurrentWindowDynamic),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::isCurrentMediaItemDynamic),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::isCurrentWindowLive),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::isCurrentMediaItemLive),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::getCurrentLiveOffset),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::isCurrentWindowSeekable),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::isCurrentMediaItemSeekable),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::isPlayingAd),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::getCurrentAdGroupIndex),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::getCurrentAdIndexInAdGroup),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::getContentDuration),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::getContentPosition),
          commandGatedGetter(COMMAND_GET_CURRENT_MEDIA_ITEM, Player::getContentBufferedPosition),
          commandGatedGetter(COMMAND_GET_AUDIO_ATTRIBUTES, Player::getAudioAttributes),
          commandGatedCall(COMMAND_SET_VOLUME, p -> p.setVolume(0.5f)),
          commandGatedGetter(COMMAND_GET_VOLUME, Player::getVolume),
          commandGatedCall(COMMAND_SET_VOLUME, Player::mute),
          commandGatedCall(COMMAND_SET_VOLUME, Player::unmute),
          commandGatedCall(COMMAND_SET_VIDEO_SURFACE, Player::clearVideoSurface),
          commandGatedCall(
              COMMAND_SET_VIDEO_SURFACE, p -> p.clearVideoSurface(/* surface= */ null)),
          commandGatedCall(COMMAND_SET_VIDEO_SURFACE, p -> p.setVideoSurface(/* surface= */ null)),
          commandGatedCall(
              COMMAND_SET_VIDEO_SURFACE, p -> p.setVideoSurfaceHolder(/* surfaceHolder= */ null)),
          commandGatedCall(
              COMMAND_SET_VIDEO_SURFACE, p -> p.clearVideoSurfaceHolder(/* surfaceHolder= */ null)),
          commandGatedCall(
              COMMAND_SET_VIDEO_SURFACE, p -> p.setVideoSurfaceView(/* surfaceView= */ null)),
          commandGatedCall(
              COMMAND_SET_VIDEO_SURFACE, p -> p.clearVideoSurfaceView(/* surfaceView= */ null)),
          commandGatedCall(
              COMMAND_SET_VIDEO_SURFACE, p -> p.setVideoTextureView(/* textureView= */ null)),
          commandGatedCall(
              COMMAND_SET_VIDEO_SURFACE, p -> p.clearVideoTextureView(/* textureView= */ null)),
          commandGatedGetter(COMMAND_GET_TEXT, Player::getCurrentCues),
          commandGatedGetter(COMMAND_GET_DEVICE_VOLUME, Player::getDeviceVolume),
          commandGatedGetter(COMMAND_GET_DEVICE_VOLUME, Player::isDeviceMuted),
          commandGatedCall(COMMAND_SET_DEVICE_VOLUME, p -> p.setDeviceVolume(/* volume= */ 1)),
          commandGatedCall(
              COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
              p -> p.setDeviceVolume(/* volume= */ 1, /* flags= */ 0)),
          commandGatedCall(COMMAND_ADJUST_DEVICE_VOLUME, Player::increaseDeviceVolume),
          commandGatedCall(
              COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS, p -> p.increaseDeviceVolume(/* flags= */ 0)),
          commandGatedCall(COMMAND_ADJUST_DEVICE_VOLUME, Player::decreaseDeviceVolume),
          commandGatedCall(
              COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS, p -> p.decreaseDeviceVolume(/* flags= */ 0)),
          commandGatedCall(COMMAND_ADJUST_DEVICE_VOLUME, p -> p.setDeviceMuted(true)),
          commandGatedCall(
              COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS, p -> p.setDeviceMuted(true, /* flags= */ 0)),
          commandGatedCall(
              COMMAND_SET_AUDIO_ATTRIBUTES,
              p -> p.setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus= */ false)));

  @Test
  public void commandGatedAndUnguardedCalls_coverAllPlayerMethods() {
    ImmutableList.Builder<Method> coveredMethods = ImmutableList.builder();
    for (CommandGatedCall entry : COMMAND_GATED_CALLS) {
      coveredMethods.add(getInvokedPlayerMethod(entry::invoke));
    }
    for (Function<Player, @Nullable Object> getter : UNGUARDED_GETTERS) {
      coveredMethods.add(getInvokedPlayerMethod(player -> invokeGetter(getter, player)));
    }
    Player.Listener dummyListener = new Player.Listener() {};
    coveredMethods
        .add(getInvokedPlayerMethod(p -> p.addListener(dummyListener)))
        .add(getInvokedPlayerMethod(p -> p.removeListener(dummyListener)));

    assertThat(coveredMethods.build())
        .containsExactlyElementsIn(getPublicOverridableMethods(Player.class));
  }

  @Test
  public void commandGatedMethods_withoutRequiredCommand_throwIllegalStateException() {
    for (CommandGatedCall entry : COMMAND_GATED_CALLS) {
      Player delegate =
          createDelegatingPlayer(
              new Player.Commands.Builder().addAllCommands().remove(entry.requiredCommand).build());
      CommandCheckingForwardingPlayer player = new CommandCheckingForwardingPlayer(delegate);
      String message =
          "Expected IllegalStateException for " + getInvokedPlayerMethod(entry::invoke);

      assertThrows(message, IllegalStateException.class, () -> entry.invoke(player));
      entry.invoke(verify(delegate, never()));
    }
  }

  @Test
  public void commandGatedMethods_withOnlyRequiredCommandAvailable_forwardToDelegate() {
    for (CommandGatedCall entry : COMMAND_GATED_CALLS) {
      Player delegate =
          createDelegatingPlayer(new Player.Commands.Builder().add(entry.requiredCommand).build());
      CommandCheckingForwardingPlayer player = new CommandCheckingForwardingPlayer(delegate);

      entry.invoke(player);

      entry.invoke(verify(delegate));
    }
  }

  @Test
  public void unguardedMethods_withNoCommandsAvailable_forwardToDelegate() {
    for (Function<Player, @Nullable Object> getter : UNGUARDED_GETTERS) {
      Player delegate = createDelegatingPlayer(Player.Commands.EMPTY);
      CommandCheckingForwardingPlayer player = new CommandCheckingForwardingPlayer(delegate);

      invokeGetter(getter, player);

      invokeGetter(getter, verify(delegate));
    }
  }

  @Test
  public void addAndRemoveListener_withNoCommandsAvailable_forwardToDelegate() {
    Player delegate = createDelegatingPlayer(Player.Commands.EMPTY);
    CommandCheckingForwardingPlayer player = new CommandCheckingForwardingPlayer(delegate);
    Player.Listener listener = new Player.Listener() {};

    player.addListener(listener);
    player.removeListener(listener);

    verify(delegate).addListener(any());
    verify(delegate).removeListener(any());
  }

  @Test
  public void getCurrentMediaItem_withoutGetTimelineCommand_succeeds() {
    MediaItem mediaItem = new MediaItem.Builder().setMediaId("id").build();
    State state =
        new State.Builder()
            .setAvailableCommands(
                new Player.Commands.Builder().add(COMMAND_GET_CURRENT_MEDIA_ITEM).build())
            .setPlaylist(
                ImmutableList.of(new MediaItemData.Builder("uid").setMediaItem(mediaItem).build()))
            .build();
    CommandCheckingForwardingPlayer player =
        new CommandCheckingForwardingPlayer(new NoOpSimpleBasePlayer(state));

    assertThat(player.getCurrentMediaItem()).isEqualTo(mediaItem);
    assertThrows(IllegalStateException.class, player::getCurrentTimeline);
  }

  @Test
  public void getDuration_whilePlayingAdWithoutGetTimelineCommand_succeeds() {
    AdPlaybackState adPlaybackState =
        new AdPlaybackState(/* adsId= */ "ads", /* adGroupTimesUs...= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAdDurationsUs(/* adGroupIndex= */ 0, /* adDurationsUs...= */ 5_000_000L);
    State state =
        new State.Builder()
            .setAvailableCommands(
                new Player.Commands.Builder().add(COMMAND_GET_CURRENT_MEDIA_ITEM).build())
            .setPlaylist(
                ImmutableList.of(
                    new MediaItemData.Builder("uid")
                        .setPeriods(
                            ImmutableList.of(
                                new PeriodData.Builder("period")
                                    .setDurationUs(10_000_000L)
                                    .setAdPlaybackState(adPlaybackState)
                                    .build()))
                        .build()))
            .setCurrentAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
            .build();
    CommandCheckingForwardingPlayer player =
        new CommandCheckingForwardingPlayer(new NoOpSimpleBasePlayer(state));

    assertThat(player.getDuration()).isEqualTo(5_000L);
    assertThrows(IllegalStateException.class, player::getCurrentPeriodIndex);
  }

  @Test
  public void seekToPrevious_withoutGetCommands_succeeds() {
    FakePlayer backingPlayer =
        new FakePlayer.Builder()
            .setPlaybackState(Player.STATE_READY)
            .setPlaylist(
                ImmutableList.of(
                    new MediaItemData.Builder("uid1").setIsSeekable(true).build(),
                    new MediaItemData.Builder("uid2").setIsSeekable(true).build()))
            .setBufferingDelayMs(0)
            .build();
    backingPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 0);
    backingPlayer.removeCommands(
        COMMAND_GET_TIMELINE,
        COMMAND_GET_CURRENT_MEDIA_ITEM,
        COMMAND_GET_METADATA,
        COMMAND_GET_VOLUME,
        COMMAND_GET_TRACKS);
    CommandCheckingForwardingPlayer player = new CommandCheckingForwardingPlayer(backingPlayer);

    player.seekToPrevious();

    assertThat(backingPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
  }

  @Test
  public void onEvents_passesCommandCheckingForwardingPlayerAsArgument() {
    FakePlayer backingPlayer = new FakePlayer.Builder().build();
    backingPlayer.removeCommands(COMMAND_GET_VOLUME);
    CommandCheckingForwardingPlayer player = new CommandCheckingForwardingPlayer(backingPlayer);
    AtomicReference<Player> callbackPlayer = new AtomicReference<>();
    player.addListener(
        new Player.Listener() {
          @Override
          public void onEvents(Player eventPlayer, Player.Events events) {
            callbackPlayer.set(eventPlayer);
          }
        });

    player.setPlayWhenReady(true);
    ShadowLooper.idleMainLooper();

    Player receivedPlayer = callbackPlayer.get();
    assertThat(receivedPlayer).isSameInstanceAs(player);
    assertThrows(IllegalStateException.class, receivedPlayer::getVolume);
  }

  private static Player createDelegatingPlayer(Player.Commands availableCommands) {
    State state =
        new State.Builder()
            .setAvailableCommands(availableCommands)
            .setPlaylist(ImmutableList.of(new MediaItemData.Builder("uid").build()))
            .build();
    return mock(Player.class, delegatesTo(new NoOpSimpleBasePlayer(state)));
  }

  private static void invokeGetter(Function<Player, @Nullable Object> getter, Player player) {
    @Nullable Object unused = getter.apply(player);
  }

  private static Method getInvokedPlayerMethod(Consumer<Player> call) {
    AtomicReference<@Nullable Method> invokedMethod = new AtomicReference<>();
    Player recordingProxy =
        (Player)
            Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                  checkState(
                      invokedMethod.compareAndSet(null, method),
                      "Expected a single Player method invocation, but also saw %s",
                      method);
                  return defaultReturnValue(method.getReturnType());
                });
    call.accept(recordingProxy);
    return checkNotNull(invokedMethod.get(), "Expected a Player method invocation");
  }

  private static @Nullable Object defaultReturnValue(Class<?> returnType) {
    if (returnType == void.class || !returnType.isPrimitive()) {
      return null;
    }
    return Array.get(Array.newInstance(returnType, 1), 0);
  }

  private static CommandGatedCall commandGatedCall(
      @Player.Command int requiredCommand, Consumer<Player> call) {
    return new CommandGatedCall(requiredCommand, call);
  }

  private static CommandGatedCall commandGatedGetter(
      @Player.Command int requiredCommand, Function<Player, @Nullable Object> getter) {
    return new CommandGatedCall(requiredCommand, player -> invokeGetter(getter, player));
  }

  private static final class CommandGatedCall {
    @Player.Command final int requiredCommand;
    private final Consumer<Player> call;

    private CommandGatedCall(@Player.Command int requiredCommand, Consumer<Player> call) {
      this.requiredCommand = requiredCommand;
      this.call = call;
    }

    void invoke(Player player) {
      call.accept(player);
    }
  }

  private static final class NoOpSimpleBasePlayer extends SimpleBasePlayer {

    private final State state;

    private NoOpSimpleBasePlayer(State state) {
      super(Looper.myLooper());
      this.state = state;
    }

    @Override
    protected State getState() {
      return state;
    }

    @Override
    protected ListenableFuture<?> handleSetPlayWhenReady(boolean playWhenReady) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handlePrepare() {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleStop() {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleRelease() {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSetRepeatMode(@Player.RepeatMode int repeatMode) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSetShuffleModeEnabled(boolean shuffleModeEnabled) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSetPlaybackParameters(
        PlaybackParameters playbackParameters) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSetTrackSelectionParameters(
        TrackSelectionParameters trackSelectionParameters) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSetPlaylistMetadata(MediaMetadata playlistMetadata) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSetVolume(
        float volume, @C.VolumeOperationType int volumeOperationType) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSetDeviceVolume(
        int deviceVolume, @C.VolumeFlags int flags) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleIncreaseDeviceVolume(@C.VolumeFlags int flags) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleDecreaseDeviceVolume(@C.VolumeFlags int flags) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSetDeviceMuted(boolean muted, @C.VolumeFlags int flags) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSetAudioAttributes(
        AudioAttributes audioAttributes, boolean handleAudioFocus) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSetVideoOutput(Object videoOutput) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleClearVideoOutput(@Nullable Object videoOutput) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSetMediaItems(
        List<MediaItem> mediaItems, int startIndex, long startPositionMs) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleAddMediaItems(int index, List<MediaItem> mediaItems) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleMoveMediaItems(int fromIndex, int toIndex, int newIndex) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleRemoveMediaItems(int fromIndex, int toIndex) {
      return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSeek(
        int mediaItemIndex, long positionMs, @Player.Command int seekCommand) {
      return Futures.immediateVoidFuture();
    }
  }
}
