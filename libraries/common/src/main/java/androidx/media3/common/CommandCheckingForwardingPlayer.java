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

import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import androidx.media3.common.text.CueGroup;
import androidx.media3.common.util.UnstableApi;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A {@link ForwardingPlayer} that throws an {@link IllegalStateException} when a method is called
 * without its required {@link Player.Command} being {@linkplain #isCommandAvailable(int)
 * available}.
 *
 * <p>Because command availability is enforced at the forwarding boundary, internal self-calls
 * within the wrapped {@link Player} implementation (for example, convenience methods in {@link
 * BasePlayer} delegating to lower-level methods) are not intercepted, while external callers
 * (including {@link Player.Listener#onEvents(Player, Events)} callbacks) are checked.
 */
@UnstableApi
public class CommandCheckingForwardingPlayer extends ForwardingPlayer {

  /**
   * Creates a new instance that verifies command availability before forwarding operations to
   * {@code player}.
   */
  public CommandCheckingForwardingPlayer(Player player) {
    super(player);
  }

  @Override
  public void setMediaItems(List<MediaItem> mediaItems) {
    verifyCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS);
    super.setMediaItems(mediaItems);
  }

  @Override
  public void setMediaItems(List<MediaItem> mediaItems, boolean resetPosition) {
    verifyCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS);
    super.setMediaItems(mediaItems, resetPosition);
  }

  @Override
  public void setMediaItems(List<MediaItem> mediaItems, int startIndex, long startPositionMs) {
    verifyCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS);
    super.setMediaItems(mediaItems, startIndex, startPositionMs);
  }

  @Override
  public void setMediaItem(MediaItem mediaItem) {
    verifyCommandAvailable(COMMAND_SET_MEDIA_ITEM);
    super.setMediaItem(mediaItem);
  }

  @Override
  public void setMediaItem(MediaItem mediaItem, long startPositionMs) {
    verifyCommandAvailable(COMMAND_SET_MEDIA_ITEM);
    super.setMediaItem(mediaItem, startPositionMs);
  }

  @Override
  public void setMediaItem(MediaItem mediaItem, boolean resetPosition) {
    verifyCommandAvailable(COMMAND_SET_MEDIA_ITEM);
    super.setMediaItem(mediaItem, resetPosition);
  }

  @Override
  public void addMediaItem(MediaItem mediaItem) {
    verifyCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS);
    super.addMediaItem(mediaItem);
  }

  @Override
  public void addMediaItem(int index, MediaItem mediaItem) {
    verifyCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS);
    super.addMediaItem(index, mediaItem);
  }

  @Override
  public void addMediaItems(List<MediaItem> mediaItems) {
    verifyCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS);
    super.addMediaItems(mediaItems);
  }

  @Override
  public void addMediaItems(int index, List<MediaItem> mediaItems) {
    verifyCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS);
    super.addMediaItems(index, mediaItems);
  }

  @Override
  public void moveMediaItem(int currentIndex, int newIndex) {
    verifyCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS);
    super.moveMediaItem(currentIndex, newIndex);
  }

  @Override
  public void moveMediaItems(int fromIndex, int toIndex, int newIndex) {
    verifyCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS);
    super.moveMediaItems(fromIndex, toIndex, newIndex);
  }

  @Override
  public void replaceMediaItem(int index, MediaItem mediaItem) {
    verifyCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS);
    super.replaceMediaItem(index, mediaItem);
  }

  @Override
  public void replaceMediaItems(int fromIndex, int toIndex, List<MediaItem> mediaItems) {
    verifyCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS);
    super.replaceMediaItems(fromIndex, toIndex, mediaItems);
  }

  @Override
  public void removeMediaItem(int index) {
    verifyCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS);
    super.removeMediaItem(index);
  }

  @Override
  public void removeMediaItems(int fromIndex, int toIndex) {
    verifyCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS);
    super.removeMediaItems(fromIndex, toIndex);
  }

  @Override
  public void clearMediaItems() {
    verifyCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS);
    super.clearMediaItems();
  }

  @Override
  public void prepare() {
    verifyCommandAvailable(COMMAND_PREPARE);
    super.prepare();
  }

  @Override
  public void play() {
    verifyCommandAvailable(COMMAND_PLAY_PAUSE);
    super.play();
  }

  @Override
  public void pause() {
    verifyCommandAvailable(COMMAND_PLAY_PAUSE);
    super.pause();
  }

  @Override
  public void setPlayWhenReady(boolean playWhenReady) {
    verifyCommandAvailable(COMMAND_PLAY_PAUSE);
    super.setPlayWhenReady(playWhenReady);
  }

  @Override
  public void setRepeatMode(@RepeatMode int repeatMode) {
    verifyCommandAvailable(COMMAND_SET_REPEAT_MODE);
    super.setRepeatMode(repeatMode);
  }

  @Override
  public void setShuffleModeEnabled(boolean shuffleModeEnabled) {
    verifyCommandAvailable(COMMAND_SET_SHUFFLE_MODE);
    super.setShuffleModeEnabled(shuffleModeEnabled);
  }

  @Override
  public void seekToDefaultPosition() {
    verifyCommandAvailable(COMMAND_SEEK_TO_DEFAULT_POSITION);
    super.seekToDefaultPosition();
  }

  @Override
  public void seekToDefaultPosition(int mediaItemIndex) {
    verifyCommandAvailable(COMMAND_SEEK_TO_MEDIA_ITEM);
    super.seekToDefaultPosition(mediaItemIndex);
  }

  @Override
  public void seekTo(long positionMs) {
    verifyCommandAvailable(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM);
    super.seekTo(positionMs);
  }

  @Override
  public void seekTo(int mediaItemIndex, long positionMs) {
    verifyCommandAvailable(COMMAND_SEEK_TO_MEDIA_ITEM);
    super.seekTo(mediaItemIndex, positionMs);
  }

  @Override
  public void seekBack() {
    verifyCommandAvailable(COMMAND_SEEK_BACK);
    super.seekBack();
  }

  @Override
  public void seekForward() {
    verifyCommandAvailable(COMMAND_SEEK_FORWARD);
    super.seekForward();
  }

  @Override
  public boolean hasPreviousMediaItem() {
    verifyCommandAvailable(COMMAND_GET_TIMELINE);
    return super.hasPreviousMediaItem();
  }

  @Override
  public void seekToPreviousMediaItem() {
    verifyCommandAvailable(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM);
    super.seekToPreviousMediaItem();
  }

  @Override
  public void seekToPrevious() {
    verifyCommandAvailable(COMMAND_SEEK_TO_PREVIOUS);
    super.seekToPrevious();
  }

  @Override
  public boolean hasNextMediaItem() {
    verifyCommandAvailable(COMMAND_GET_TIMELINE);
    return super.hasNextMediaItem();
  }

  @Override
  public void seekToNextMediaItem() {
    verifyCommandAvailable(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM);
    super.seekToNextMediaItem();
  }

  @Override
  public void seekToNext() {
    verifyCommandAvailable(COMMAND_SEEK_TO_NEXT);
    super.seekToNext();
  }

  @Override
  public void setPlaybackParameters(PlaybackParameters playbackParameters) {
    verifyCommandAvailable(COMMAND_SET_SPEED_AND_PITCH);
    super.setPlaybackParameters(playbackParameters);
  }

  @Override
  public void setPlaybackSpeed(float speed) {
    verifyCommandAvailable(COMMAND_SET_SPEED_AND_PITCH);
    super.setPlaybackSpeed(speed);
  }

  @Override
  public void stop() {
    verifyCommandAvailable(COMMAND_STOP);
    super.stop();
  }

  @Override
  public void release() {
    verifyCommandAvailable(COMMAND_RELEASE);
    super.release();
  }

  @Override
  public Tracks getCurrentTracks() {
    verifyCommandAvailable(COMMAND_GET_TRACKS);
    return super.getCurrentTracks();
  }

  @Override
  public void setTrackSelectionParameters(TrackSelectionParameters parameters) {
    verifyCommandAvailable(COMMAND_SET_TRACK_SELECTION_PARAMETERS);
    super.setTrackSelectionParameters(parameters);
  }

  @Override
  public MediaMetadata getMediaMetadata() {
    verifyCommandAvailable(COMMAND_GET_METADATA);
    return super.getMediaMetadata();
  }

  @Override
  public MediaMetadata getPlaylistMetadata() {
    verifyCommandAvailable(COMMAND_GET_METADATA);
    return super.getPlaylistMetadata();
  }

  @Override
  public void setPlaylistMetadata(MediaMetadata mediaMetadata) {
    verifyCommandAvailable(COMMAND_SET_PLAYLIST_METADATA);
    super.setPlaylistMetadata(mediaMetadata);
  }

  @Override
  public Timeline getCurrentTimeline() {
    verifyCommandAvailable(COMMAND_GET_TIMELINE);
    return super.getCurrentTimeline();
  }

  @Override
  public int getCurrentPeriodIndex() {
    verifyCommandAvailable(COMMAND_GET_TIMELINE);
    return super.getCurrentPeriodIndex();
  }

  /**
   * @deprecated Use {@link #getCurrentMediaItemIndex()} instead.
   */
  @SuppressWarnings("deprecation") // Intentionally forwarding deprecated method
  @Deprecated
  @Override
  public int getCurrentWindowIndex() {
    verifyCommandAvailable(COMMAND_GET_TIMELINE);
    return super.getCurrentWindowIndex();
  }

  @Override
  public int getCurrentMediaItemIndex() {
    verifyCommandAvailable(COMMAND_GET_TIMELINE);
    return super.getCurrentMediaItemIndex();
  }

  @Override
  public int getNextMediaItemIndex() {
    verifyCommandAvailable(COMMAND_GET_TIMELINE);
    return super.getNextMediaItemIndex();
  }

  /**
   * @deprecated Use {@link #getPreviousMediaItemIndex()} instead.
   */
  @SuppressWarnings("deprecation") // Intentionally forwarding deprecated method
  @Deprecated
  @Override
  public int getPreviousWindowIndex() {
    verifyCommandAvailable(COMMAND_GET_TIMELINE);
    return super.getPreviousWindowIndex();
  }

  @Override
  public int getPreviousMediaItemIndex() {
    verifyCommandAvailable(COMMAND_GET_TIMELINE);
    return super.getPreviousMediaItemIndex();
  }

  @Override
  public @Nullable MediaItem getCurrentMediaItem() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.getCurrentMediaItem();
  }

  @Override
  public int getMediaItemCount() {
    verifyCommandAvailable(COMMAND_GET_TIMELINE);
    return super.getMediaItemCount();
  }

  @Override
  public MediaItem getMediaItemAt(int index) {
    verifyCommandAvailable(COMMAND_GET_TIMELINE);
    return super.getMediaItemAt(index);
  }

  @Override
  public long getDuration() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.getDuration();
  }

  @Override
  public long getCurrentPosition() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.getCurrentPosition();
  }

  @Override
  public long getBufferedPosition() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.getBufferedPosition();
  }

  @Override
  public long getTotalBufferedDuration() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.getTotalBufferedDuration();
  }

  /**
   * @deprecated Use {@link #isCurrentMediaItemDynamic()} instead.
   */
  @SuppressWarnings("deprecation") // Intentionally forwarding deprecated method
  @Deprecated
  @Override
  public boolean isCurrentWindowDynamic() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.isCurrentWindowDynamic();
  }

  @Override
  public boolean isCurrentMediaItemDynamic() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.isCurrentMediaItemDynamic();
  }

  /**
   * @deprecated Use {@link #isCurrentMediaItemLive()} instead.
   */
  @SuppressWarnings("deprecation") // Intentionally forwarding deprecated method
  @Deprecated
  @Override
  public boolean isCurrentWindowLive() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.isCurrentWindowLive();
  }

  @Override
  public boolean isCurrentMediaItemLive() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.isCurrentMediaItemLive();
  }

  @Override
  public long getCurrentLiveOffset() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.getCurrentLiveOffset();
  }

  /**
   * @deprecated Use {@link #isCurrentMediaItemSeekable()} instead.
   */
  @SuppressWarnings("deprecation") // Intentionally forwarding deprecated method
  @Deprecated
  @Override
  public boolean isCurrentWindowSeekable() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.isCurrentWindowSeekable();
  }

  @Override
  public boolean isCurrentMediaItemSeekable() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.isCurrentMediaItemSeekable();
  }

  @Override
  public boolean isPlayingAd() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.isPlayingAd();
  }

  @Override
  public int getCurrentAdGroupIndex() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.getCurrentAdGroupIndex();
  }

  @Override
  public int getCurrentAdIndexInAdGroup() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.getCurrentAdIndexInAdGroup();
  }

  @Override
  public long getContentDuration() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.getContentDuration();
  }

  @Override
  public long getContentPosition() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.getContentPosition();
  }

  @Override
  public long getContentBufferedPosition() {
    verifyCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM);
    return super.getContentBufferedPosition();
  }

  @Override
  public AudioAttributes getAudioAttributes() {
    verifyCommandAvailable(COMMAND_GET_AUDIO_ATTRIBUTES);
    return super.getAudioAttributes();
  }

  @Override
  public void setVolume(float volume) {
    verifyCommandAvailable(COMMAND_SET_VOLUME);
    super.setVolume(volume);
  }

  @Override
  public float getVolume() {
    verifyCommandAvailable(COMMAND_GET_VOLUME);
    return super.getVolume();
  }

  @Override
  public void mute() {
    verifyCommandAvailable(COMMAND_SET_VOLUME);
    super.mute();
  }

  @Override
  public void unmute() {
    verifyCommandAvailable(COMMAND_SET_VOLUME);
    super.unmute();
  }

  @Override
  public void clearVideoSurface() {
    verifyCommandAvailable(COMMAND_SET_VIDEO_SURFACE);
    super.clearVideoSurface();
  }

  @Override
  public void clearVideoSurface(@Nullable Surface surface) {
    verifyCommandAvailable(COMMAND_SET_VIDEO_SURFACE);
    super.clearVideoSurface(surface);
  }

  @Override
  public void setVideoSurface(@Nullable Surface surface) {
    verifyCommandAvailable(COMMAND_SET_VIDEO_SURFACE);
    super.setVideoSurface(surface);
  }

  @Override
  public void setVideoSurfaceHolder(@Nullable SurfaceHolder surfaceHolder) {
    verifyCommandAvailable(COMMAND_SET_VIDEO_SURFACE);
    super.setVideoSurfaceHolder(surfaceHolder);
  }

  @Override
  public void clearVideoSurfaceHolder(@Nullable SurfaceHolder surfaceHolder) {
    verifyCommandAvailable(COMMAND_SET_VIDEO_SURFACE);
    super.clearVideoSurfaceHolder(surfaceHolder);
  }

  @Override
  public void setVideoSurfaceView(@Nullable SurfaceView surfaceView) {
    verifyCommandAvailable(COMMAND_SET_VIDEO_SURFACE);
    super.setVideoSurfaceView(surfaceView);
  }

  @Override
  public void clearVideoSurfaceView(@Nullable SurfaceView surfaceView) {
    verifyCommandAvailable(COMMAND_SET_VIDEO_SURFACE);
    super.clearVideoSurfaceView(surfaceView);
  }

  @Override
  public void setVideoTextureView(@Nullable TextureView textureView) {
    verifyCommandAvailable(COMMAND_SET_VIDEO_SURFACE);
    super.setVideoTextureView(textureView);
  }

  @Override
  public void clearVideoTextureView(@Nullable TextureView textureView) {
    verifyCommandAvailable(COMMAND_SET_VIDEO_SURFACE);
    super.clearVideoTextureView(textureView);
  }

  @Override
  public CueGroup getCurrentCues() {
    verifyCommandAvailable(COMMAND_GET_TEXT);
    return super.getCurrentCues();
  }

  @Override
  public int getDeviceVolume() {
    verifyCommandAvailable(COMMAND_GET_DEVICE_VOLUME);
    return super.getDeviceVolume();
  }

  @Override
  public boolean isDeviceMuted() {
    verifyCommandAvailable(COMMAND_GET_DEVICE_VOLUME);
    return super.isDeviceMuted();
  }

  /**
   * @deprecated Use {@link #setDeviceVolume(int, int)} instead.
   */
  @SuppressWarnings("deprecation") // Intentionally forwarding deprecated method
  @Deprecated
  @Override
  public void setDeviceVolume(int volume) {
    verifyCommandAvailable(COMMAND_SET_DEVICE_VOLUME);
    super.setDeviceVolume(volume);
  }

  @Override
  public void setDeviceVolume(int volume, @C.VolumeFlags int flags) {
    verifyCommandAvailable(COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS);
    super.setDeviceVolume(volume, flags);
  }

  /**
   * @deprecated Use {@link #increaseDeviceVolume(int)} instead.
   */
  @SuppressWarnings("deprecation") // Intentionally forwarding deprecated method
  @Deprecated
  @Override
  public void increaseDeviceVolume() {
    verifyCommandAvailable(COMMAND_ADJUST_DEVICE_VOLUME);
    super.increaseDeviceVolume();
  }

  @Override
  public void increaseDeviceVolume(@C.VolumeFlags int flags) {
    verifyCommandAvailable(COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS);
    super.increaseDeviceVolume(flags);
  }

  /**
   * @deprecated Use {@link #decreaseDeviceVolume(int)} instead.
   */
  @SuppressWarnings("deprecation") // Intentionally forwarding deprecated method
  @Deprecated
  @Override
  public void decreaseDeviceVolume() {
    verifyCommandAvailable(COMMAND_ADJUST_DEVICE_VOLUME);
    super.decreaseDeviceVolume();
  }

  @Override
  public void decreaseDeviceVolume(@C.VolumeFlags int flags) {
    verifyCommandAvailable(COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS);
    super.decreaseDeviceVolume(flags);
  }

  /**
   * @deprecated Use {@link #setDeviceMuted(boolean, int)} instead.
   */
  @SuppressWarnings("deprecation") // Intentionally forwarding deprecated method
  @Deprecated
  @Override
  public void setDeviceMuted(boolean muted) {
    verifyCommandAvailable(COMMAND_ADJUST_DEVICE_VOLUME);
    super.setDeviceMuted(muted);
  }

  @Override
  public void setDeviceMuted(boolean muted, @C.VolumeFlags int flags) {
    verifyCommandAvailable(COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS);
    super.setDeviceMuted(muted, flags);
  }

  @Override
  public void setAudioAttributes(AudioAttributes audioAttributes, boolean handleAudioFocus) {
    verifyCommandAvailable(COMMAND_SET_AUDIO_ATTRIBUTES);
    super.setAudioAttributes(audioAttributes, handleAudioFocus);
  }

  private void verifyCommandAvailable(@Command int command) {
    if (!isCommandAvailable(command)) {
      throw new IllegalStateException(
          "Command " + command + " is not available in availableCommands");
    }
  }
}
