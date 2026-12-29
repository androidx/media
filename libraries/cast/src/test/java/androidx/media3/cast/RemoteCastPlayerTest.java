/*
 * Copyright (C) 2019 The Android Open Source Project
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
package androidx.media3.cast;

import static androidx.media3.cast.CastTrackSelector.TRACK_SELECTION_REQUEST_REASON_INVALIDATION;
import static androidx.media3.cast.CastTrackSelector.TRACK_SELECTION_REQUEST_REASON_PARAMETER_CHANGE;
import static androidx.media3.cast.CastTrackSelector.TRACK_SELECTION_REQUEST_REASON_RECEIVER_UPDATE;
import static androidx.media3.common.Player.COMMAND_ADJUST_DEVICE_VOLUME;
import static androidx.media3.common.Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS;
import static androidx.media3.common.Player.COMMAND_CHANGE_MEDIA_ITEMS;
import static androidx.media3.common.Player.COMMAND_GET_AUDIO_ATTRIBUTES;
import static androidx.media3.common.Player.COMMAND_GET_CURRENT_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_GET_DEVICE_VOLUME;
import static androidx.media3.common.Player.COMMAND_GET_METADATA;
import static androidx.media3.common.Player.COMMAND_GET_TEXT;
import static androidx.media3.common.Player.COMMAND_GET_TIMELINE;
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
import static androidx.media3.common.Player.COMMAND_SET_DEVICE_VOLUME;
import static androidx.media3.common.Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS;
import static androidx.media3.common.Player.COMMAND_SET_MEDIA_ITEM;
import static androidx.media3.common.Player.COMMAND_SET_PLAYLIST_METADATA;
import static androidx.media3.common.Player.COMMAND_SET_REPEAT_MODE;
import static androidx.media3.common.Player.COMMAND_SET_SHUFFLE_MODE;
import static androidx.media3.common.Player.COMMAND_SET_SPEED_AND_PITCH;
import static androidx.media3.common.Player.COMMAND_SET_VIDEO_SURFACE;
import static androidx.media3.common.Player.COMMAND_SET_VOLUME;
import static androidx.media3.common.Player.COMMAND_STOP;
import static androidx.media3.common.Player.DISCONTINUITY_REASON_REMOVE;
import static androidx.media3.common.Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED;
import static androidx.media3.common.Player.STATE_IDLE;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.collect.ImmutableSet.toImmutableSet;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.net.Uri;
import android.os.Looper;
import androidx.media3.cast.CastTrackSelector.CastTrackSelectorRequest;
import androidx.media3.cast.CastTrackSelector.CastTrackSelectorResult;
import androidx.media3.common.C;
import androidx.media3.common.DeviceInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.Player.Listener;
import androidx.media3.common.Timeline;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.android.gms.cast.CastStatusCodes;
import com.google.android.gms.cast.MediaError;
import com.google.android.gms.cast.MediaInfo;
import com.google.android.gms.cast.MediaLiveSeekableRange;
import com.google.android.gms.cast.MediaLoadRequestData;
import com.google.android.gms.cast.MediaQueueData;
import com.google.android.gms.cast.MediaQueueItem;
import com.google.android.gms.cast.MediaSeekOptions;
import com.google.android.gms.cast.MediaStatus;
import com.google.android.gms.cast.MediaTrack;
import com.google.android.gms.cast.framework.CastContext;
import com.google.android.gms.cast.framework.CastSession;
import com.google.android.gms.cast.framework.SessionManager;
import com.google.android.gms.cast.framework.SessionManagerListener;
import com.google.android.gms.cast.framework.media.MediaQueue;
import com.google.android.gms.cast.framework.media.RemoteMediaClient;
import com.google.android.gms.cast.framework.media.RemoteMediaClient.MediaChannelResult;
import com.google.android.gms.common.api.PendingResult;
import com.google.android.gms.common.api.ResultCallback;
import com.google.android.gms.common.api.Status;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.primitives.Longs;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONException;
import org.json.JSONObject;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;
import org.mockito.quality.Strictness;

/** Tests for {@link RemoteCastPlayer}. */
@RunWith(AndroidJUnit4.class)
public class RemoteCastPlayerTest {
  @Rule public final MockitoRule mockito = MockitoJUnit.rule().strictness(Strictness.STRICT_STUBS);

  private static final MediaTrack FAKE_MEDIA_TRACK_AUDIO =
      new MediaTrack.Builder(0, MediaTrack.TYPE_AUDIO).build();
  private static final MediaTrack FAKE_MEDIA_TRACK_VIDEO =
      new MediaTrack.Builder(1, MediaTrack.TYPE_VIDEO).build();

  private RemoteCastPlayer remoteCastPlayer;
  private DefaultMediaItemConverter mediaItemConverter;
  private CastTrackSelector spyTrackSelector;
  private com.google.android.gms.cast.Cast.Listener castListener;
  private SessionManagerListener<CastSession> sessionManagerListener;
  private RemoteMediaClient.Callback remoteMediaClientCallback;
  private MediaQueue.Callback mediaQueueCallback;
  private RemoteMediaClient.ProgressListener progressListener;

  @Mock private RemoteMediaClient mockRemoteMediaClient;
  @Mock private MediaStatus mockMediaStatus;
  @Mock private MediaQueue mockMediaQueue;
  @Mock private CastContext mockCastContext;
  @Mock private SessionManager mockSessionManager;
  @Mock private CastSession mockCastSession;
  @Mock private Listener mockListener;
  @Mock private PendingResult<RemoteMediaClient.MediaChannelResult> mockPendingResult;
  @Mock private SessionAvailabilityListener mockSessionAvailabilityListener;

  @Captor private ArgumentCaptor<CastTrackSelectorRequest> trackSelectionArgumentCaptor;

  @Captor private ArgumentCaptor<Tracks> tracksArgumentCaptor;
  @Captor private ArgumentCaptor<long[]> trackIdsCaptor;

  @Captor
  private ArgumentCaptor<ResultCallback<RemoteMediaClient.MediaChannelResult>>
      setResultCallbackArgumentCaptor;

  @Captor
  private ArgumentCaptor<com.google.android.gms.cast.Cast.Listener> castListenerArgumentCaptor;

  @Captor private ArgumentCaptor<SessionManagerListener<CastSession>> sessionManagerListenerCaptor;

  @Captor
  private ArgumentCaptor<RemoteMediaClient.Callback> remoteMediaClientCallbackArgumentCaptor;

  @Captor private ArgumentCaptor<MediaQueue.Callback> mediaQueueCallbackArgumentCaptor;
  @Captor private ArgumentCaptor<MediaLoadRequestData> loadArgumentCaptor;
  @Captor private ArgumentCaptor<MediaQueueItem[]> queueItemsArgumentCaptor;
  @Captor private ArgumentCaptor<MediaItem> mediaItemCaptor;
  @Captor private ArgumentCaptor<RemoteMediaClient.ProgressListener> progressListenerArgumentCaptor;

  private final List<ResultCallback<? super MediaChannelResult>> pendingResultCallbacks =
      new ArrayList<>();
  private final List<MediaQueueItem> sentQueueItems = new ArrayList<>();
  private final Map<Integer, MediaQueueItem> remoteQueueItemsById = new HashMap<>();
  private PendingResult<MediaChannelResult> defaultPendingResult;
  private MediaChannelResult defaultSuccessResult;

  // Receiver state reported by mockRemoteMediaClient, mockMediaStatus and mockMediaQueue. Tests
  // set these fields instead of stubbing the getters, so that tests that never read some of the
  // state don't have unused stubbings.
  private @Nullable CastSession currentCastSession;
  private @Nullable RemoteMediaClient currentRemoteMediaClient;
  private @Nullable MediaStatus currentMediaStatus;
  private int[] remoteQueueItemIds = new int[0];
  private List<MediaQueueItem> remoteQueueItems = ImmutableList.of();
  private int remoteCurrentItemId;
  private MediaQueueItem remoteCurrentItem;
  private long remoteStreamPositionMs;

  @Before
  public void setUp() {
    defaultPendingResult = new RecordingPendingResult();
    defaultSuccessResult = new FakeMediaChannelResult(CastStatusCodes.SUCCESS);
    when(mockCastContext.getSessionManager()).thenReturn(mockSessionManager);
    lenient()
        .when(mockSessionManager.getCurrentCastSession())
        .thenAnswer(inv -> currentCastSession);
    lenient()
        .when(mockCastSession.getRemoteMediaClient())
        .thenAnswer(inv -> currentRemoteMediaClient);
    lenient().when(mockRemoteMediaClient.getMediaStatus()).thenAnswer(inv -> currentMediaStatus);
    // Make the remote media client present the same default values as ExoPlayer:
    lenient().when(mockRemoteMediaClient.isPaused()).thenReturn(true);
    lenient()
        .when(mockMediaStatus.getQueueRepeatMode())
        .thenReturn(MediaStatus.REPEAT_MODE_REPEAT_OFF);
    lenient().when(mockMediaStatus.getStreamVolume()).thenReturn(1.0);
    lenient().when(mockMediaStatus.getPlaybackRate()).thenReturn(1.0d);
    // Shared defaults are stubbed leniently so STRICT_STUBS won't fail tests that don't use them,
    // while still catching unused stubbings in individual tests.
    lenient().when(mockRemoteMediaClient.getCurrentItem()).thenAnswer(inv -> remoteCurrentItem);
    lenient()
        .when(mockRemoteMediaClient.getApproximateStreamPosition())
        .thenAnswer(inv -> remoteStreamPositionMs);
    lenient().when(mockRemoteMediaClient.play()).thenReturn(mockPendingResult);
    lenient().when(mockRemoteMediaClient.pause()).thenReturn(mockPendingResult);
    lenient()
        .when(mockRemoteMediaClient.queueSetRepeatMode(anyInt(), any()))
        .thenReturn(mockPendingResult);
    lenient()
        .when(mockRemoteMediaClient.load(any(MediaLoadRequestData.class)))
        .thenAnswer(inv -> {
          MediaLoadRequestData requestData = inv.getArgument(0);
          MediaQueueData queueData = requestData.getQueueData();
          if (queueData != null && queueData.getItems() != null) {
            sentQueueItems.addAll(queueData.getItems());
          }
          return defaultPendingResult;
        });
    lenient()
        .when(mockRemoteMediaClient.queueInsertItems(any(MediaQueueItem[].class), anyInt(), any()))
        .thenAnswer(inv -> {
          MediaQueueItem[] items = inv.getArgument(0);
          sentQueueItems.addAll(Arrays.asList(items));
          return defaultPendingResult;
        });
    lenient()
        .when(mockRemoteMediaClient.queueReorderItems(any(int[].class), anyInt(), any()))
        .thenReturn(defaultPendingResult);
    lenient()
        .when(mockRemoteMediaClient.queueRemoveItems(any(int[].class), any()))
        .thenReturn(defaultPendingResult);
    lenient()
        .when(mockRemoteMediaClient.queueJumpToItem(anyInt(), anyLong(), any()))
        .thenReturn(defaultPendingResult);
    lenient()
        .when(mockRemoteMediaClient.seek(any(MediaSeekOptions.class)))
        .thenReturn(defaultPendingResult);
    lenient().when(mockMediaStatus.getQueueItems()).thenAnswer(inv -> remoteQueueItems);
    lenient().when(mockMediaStatus.getCurrentItemId()).thenAnswer(inv -> remoteCurrentItemId);
    lenient()
        .when(mockMediaStatus.getItemById(anyInt()))
        .thenAnswer(inv -> remoteQueueItemsById.get(inv.<Integer>getArgument(0)));
    lenient().when(mockMediaQueue.getItemIds()).thenAnswer(inv -> remoteQueueItemIds);
    mediaItemConverter = new DefaultMediaItemConverter();
    // We need a spy to invoke the default constructor, so that the invalidation listener works.
    spyTrackSelector = spy(new DefaultResultCastTrackSelector());
    // Pre-initialize the Cast singleton with mockCastContext so RemoteCastPlayer.Builder reuses
    // it instead of attempting to load the real GMS CastContext.
    Cast unused = Cast.getSingletonInstance(mockCastContext);
    remoteCastPlayer =
        new RemoteCastPlayer.Builder(ApplicationProvider.getApplicationContext())
            .setMediaItemConverter(mediaItemConverter)
            .setTrackSelector(spyTrackSelector)
            .build();
    remoteCastPlayer.addListener(mockListener);
    verify(mockSessionManager)
        .addSessionManagerListener(sessionManagerListenerCaptor.capture(), eq(CastSession.class));
    sessionManagerListener = sessionManagerListenerCaptor.getValue();
  }

  @After
  public void tearDown() {
    remoteCastPlayer.release();
    Cast.reset();
  }

  @SuppressWarnings("deprecation")
  @Test
  public void setPlayWhenReady_masksRemoteState() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    // Populate a timeline item so the player enters STATE_READY and can emit onIsPlayingChanged.
    updateTimeLine(
        ImmutableList.of(createMediaItem(/* mediaQueueItemId= */ 1)),
        /* mediaQueueItemIds= */ new int[] {1},
        /* currentItemId= */ 1);
    reset(mockListener);
    when(mockRemoteMediaClient.play()).thenReturn(mockPendingResult);
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();

    remoteCastPlayer.play();
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
    verify(mockListener).onPlayerStateChanged(true, Player.STATE_READY);
    verify(mockListener).onIsPlayingChanged(true);
    verify(mockListener)
        .onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);

    // There is a status update in the middle, which should be hidden by masking.
    remoteMediaClientCallback.onStatusUpdated();
    verifyNoMoreInteractions(mockListener);

    // Upon result, the remoteMediaClient has updated its state according to the play() call.
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    setResultCallbackArgumentCaptor
        .getValue()
        .onResult(mock(RemoteMediaClient.MediaChannelResult.class));
    verifyNoMoreInteractions(mockListener);
  }

  @SuppressWarnings("deprecation")
  @Test
  public void setPlayWhenReadyMasking_updatesUponResultChange() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    // Populate a timeline item so the player enters STATE_READY and can emit onIsPlayingChanged.
    updateTimeLine(
        ImmutableList.of(createMediaItem(/* mediaQueueItemId= */ 1)),
        /* mediaQueueItemIds= */ new int[] {1},
        /* currentItemId= */ 1);
    reset(mockListener);
    when(mockRemoteMediaClient.play()).thenReturn(mockPendingResult);
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();

    remoteCastPlayer.play();
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
    verify(mockListener).onIsPlayingChanged(true);
    verify(mockListener).onPlayerStateChanged(true, Player.STATE_READY);
    verify(mockListener)
        .onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);

    // Upon result, the remote media client is still paused. The state should reflect that.
    setResultCallbackArgumentCaptor
        .getValue()
        .onResult(mock(RemoteMediaClient.MediaChannelResult.class));
    verify(mockListener).onPlayerStateChanged(false, Player.STATE_READY);
    verify(mockListener).onIsPlayingChanged(false);
    verify(mockListener).onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE);
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
    verifyNoMoreInteractions(mockListener);
  }

  @SuppressWarnings("deprecation")
  @Test
  public void setPlayWhenReady_correctChangeReasonOnPause() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    // Populate a timeline item so the player enters STATE_READY and can emit onIsPlayingChanged.
    updateTimeLine(
        ImmutableList.of(createMediaItem(/* mediaQueueItemId= */ 1)),
        /* mediaQueueItemIds= */ new int[] {1},
        /* currentItemId= */ 1);
    reset(mockListener);

    remoteCastPlayer.play();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
    verify(mockListener).onIsPlayingChanged(true);
    verify(mockListener).onPlayerStateChanged(true, Player.STATE_READY);
    verify(mockListener)
        .onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);

    remoteCastPlayer.pause();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
    verify(mockListener).onIsPlayingChanged(false);
    verify(mockListener)
        .onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);
    verify(mockListener).onPlayerStateChanged(false, Player.STATE_READY);
    verifyNoMoreInteractions(mockListener);
  }

  @SuppressWarnings("deprecation")
  @Test
  public void playWhenReady_changesOnStatusUpdates() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    updateTimeLine(
        ImmutableList.of(createMediaItem(/* mediaQueueItemId= */ 1)),
        /* mediaQueueItemIds= */ new int[] {1},
        /* currentItemId= */ 1);
    reset(mockListener);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);

    remoteMediaClientCallback.onStatusUpdated();

    verify(mockListener).onPlayerStateChanged(true, Player.STATE_READY);
    verify(mockListener).onPlaybackStateChanged(Player.STATE_READY);
    verify(mockListener).onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE);
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
    verify(mockListener).onIsPlayingChanged(true);
    verifyNoMoreInteractions(mockListener);
  }

  @Test
  public void playWhenReady_whenNoMediaStatusAvailable_isMasked() {
    startCastSession();
    // Lenient because RemoteCastPlayer should ignore isPaused() when getMediaStatus() is null.
    lenient().when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse(); // Verify we'll change the state.

    remoteCastPlayer.play();

    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
    verify(mockRemoteMediaClient, never()).play();

    remoteCastPlayer.pause();
    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
    verify(mockRemoteMediaClient, never()).pause();
  }

  @Test
  public void playbackParameters_defaultPlaybackSpeed_isUnitSpeed() {
    startCastSession();
    assertThat(remoteCastPlayer.getPlaybackParameters()).isEqualTo(PlaybackParameters.DEFAULT);
  }

  @Test
  public void playbackParameters_onStatusUpdated_setsRemotePlaybackSpeed() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    PlaybackParameters expectedPlaybackParameters = new PlaybackParameters(/* speed= */ 1.234f);
    when(mockMediaStatus.getPlaybackRate()).thenReturn(1.234d);

    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.getPlaybackParameters()).isEqualTo(expectedPlaybackParameters);
    verify(mockListener).onPlaybackParametersChanged(expectedPlaybackParameters);
  }

  @Test
  public void playbackParameters_onStatusUpdated_ignoreInPausedState() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    when(mockMediaStatus.getPlaybackRate()).thenReturn(0.0d);

    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.getPlaybackParameters()).isEqualTo(PlaybackParameters.DEFAULT);
    verifyNoMoreInteractions(mockListener);
  }

  @Test
  public void getPlaybackState_whileTimelineIsEmpty_isNotIdle() {
    startCastSession();
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_BUFFERING);
    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.getCurrentTimeline().isEmpty()).isTrue();
    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(STATE_IDLE);
  }

  @Test
  public void mediaQueueChanged_updatesCurrentTimeline() {
    startCastSession();
    List<MediaItem> firstPlaylist = new ArrayList<>();
    String uri1 = "http://www.google.com/video1";
    String uri2 = "http://www.google.com/video2";
    int firstItemId = 33;
    MediaItem firstMediaItem =
        new MediaItem.Builder().setUri(uri1).setMimeType(MimeTypes.APPLICATION_MPD).build();
    firstPlaylist.add(firstMediaItem);
    firstPlaylist.add(
        new MediaItem.Builder().setUri(uri2).setMimeType(MimeTypes.APPLICATION_MP4).build());
    ImmutableList<MediaItem> secondPlaylist = ImmutableList.of(firstMediaItem);
    remoteCastPlayer.setMediaItems(
        firstPlaylist, /* startIndex= */ 1, /* startPositionMs= */ 2000L);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_BUFFERING);
    updateTimeLine(
        firstPlaylist, /* mediaQueueItemIds= */ new int[] {firstItemId, 2}, /* currentItemId= */ 2);
    clearInvocations(mockListener);
    int[] streamTypes = new int[secondPlaylist.size()];
    Arrays.fill(streamTypes, MediaInfo.STREAM_TYPE_BUFFERED);
    long[] durationsMs = new long[secondPlaylist.size()];
    updateTimeLine(
        secondPlaylist,
        /* mediaQueueItemIds= */ new int[] {firstItemId},
        /* currentItemId= */ firstItemId,
        streamTypes,
        durationsMs,
        /* positionMs= */ 0,
        /* notifyStatusUpdate= */ false);

    mediaQueueCallback.mediaQueueChanged();

    Timeline newTimeline = remoteCastPlayer.getCurrentTimeline();
    verify(mockListener)
        .onTimelineChanged(eq(newTimeline), eq(Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE));
    assertThat(newTimeline.getPeriodCount()).isEqualTo(1);
    Timeline.Period period = new Timeline.Period();
    assertThat(newTimeline.getPeriod(/* periodIndex= */ 0, period).id).isNotNull();
  }

  @Test
  public void mediaQueueChanged_whileSeekPendingToRemovedItem_updatesCurrentTimeline() {
    startCastSession();
    when(mockRemoteMediaClient.queueJumpToItem(anyInt(), anyLong(), eq(null)))
        .thenReturn(mockPendingResult);
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    ImmutableList<MediaItem> mediaItems = ImmutableList.of(mediaItem1, mediaItem2);
    int[] mediaQueueItemIds = new int[] {1, 2};
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);

    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 1234);
    // Receiver queue shrinks to 1 item.
    remoteQueueItemIds = new int[] {1};
    mediaQueueCallback.mediaQueueChanged();

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
  }

  @Test
  public void
      mediaQueueChanged_mediaItemRemovedExternally_updatesTimelineAndCurrentMediaItemIndex() {
    startCastSession();
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    ImmutableList<MediaItem> mediaItems = ImmutableList.of(mediaItem1, mediaItem2);
    int[] mediaQueueItemIds = new int[] {1, 2};
    // Initialize 2-item queue and set currently playing item to item 2 (index 1)
    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);

    // Item 1 is removed externally by another source. Queue shrinks to [item 2].
    remoteQueueItemIds = new int[] {2};
    mediaQueueCallback.mediaQueueChanged();

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(remoteCastPlayer.isCurrentMediaItemSeekable()).isTrue();
  }

  @Test
  public void mediaQueueChanged_whileSeekPendingToShiftedItem_updatesMaskedIndex() {
    startCastSession();
    when(mockRemoteMediaClient.queueJumpToItem(anyInt(), anyLong(), eq(null)))
        .thenReturn(mockPendingResult);
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem mediaItem3 = createMediaItem(/* mediaQueueItemId= */ 3);
    ImmutableList<MediaItem> mediaItems = ImmutableList.of(mediaItem1, mediaItem2, mediaItem3);
    int[] mediaQueueItemIds = new int[] {1, 2, 3};
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);

    // Seek to index 2 (item 3)
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 2, /* positionMs= */ 1234);
    // Item 1 is removed, so queue on receiver becomes [item 2, item 3]
    remoteQueueItemIds = new int[] {2, 3};
    mediaQueueCallback.mediaQueueChanged();

    // Timeline length is 2, and target item 3 is now at index 1:
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.isCurrentMediaItemSeekable()).isTrue();
  }

  @Test
  public void setPlaybackParameters_speedOutOfRange_valueIsConstraintToMinAndMax() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    when(mockRemoteMediaClient.setPlaybackRate(eq(2d), any())).thenReturn(mockPendingResult);
    when(mockRemoteMediaClient.setPlaybackRate(eq(0.5d), any())).thenReturn(mockPendingResult);
    PlaybackParameters expectedMaxValuePlaybackParameters = new PlaybackParameters(/* speed= */ 2f);
    PlaybackParameters expectedMinValuePlaybackParameters =
        new PlaybackParameters(/* speed= */ 0.5f);

    remoteCastPlayer.setPlaybackParameters(new PlaybackParameters(/* speed= */ 2.001f));
    verify(mockListener).onPlaybackParametersChanged(expectedMaxValuePlaybackParameters);
    remoteCastPlayer.setPlaybackParameters(new PlaybackParameters(/* speed= */ 0.499f));
    verify(mockListener).onPlaybackParametersChanged(expectedMinValuePlaybackParameters);
  }

  @Test
  public void setPlaybackParameters_masksPendingState() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    PlaybackParameters playbackParameters = new PlaybackParameters(/* speed= */ 1.234f);
    when(mockRemoteMediaClient.setPlaybackRate(eq((double) 1.234f), any()))
        .thenReturn(mockPendingResult);

    remoteCastPlayer.setPlaybackParameters(playbackParameters);

    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    assertThat(remoteCastPlayer.getPlaybackParameters().speed).isEqualTo(1.234f);
    verify(mockListener).onPlaybackParametersChanged(playbackParameters);

    // Simulate a status update while the update is pending that must not override the masked speed.
    when(mockMediaStatus.getPlaybackRate()).thenReturn(99.0d);
    remoteMediaClientCallback.onStatusUpdated();
    assertThat(remoteCastPlayer.getPlaybackParameters().speed).isEqualTo(1.234f);

    // Call the captured result callback when the device responds. The listener must not be called.
    when(mockMediaStatus.getPlaybackRate()).thenReturn(1.234d);
    setResultCallbackArgumentCaptor
        .getValue()
        .onResult(mock(RemoteMediaClient.MediaChannelResult.class));
    assertThat(remoteCastPlayer.getPlaybackParameters().speed).isEqualTo(1.234f);
    verifyNoMoreInteractions(mockListener);
  }

  @Test
  public void setPlaybackParameters_speedChangeNotSupported_resetOnResultCallback() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    when(mockRemoteMediaClient.setPlaybackRate(eq((double) 1.234f), any()))
        .thenReturn(mockPendingResult);
    PlaybackParameters playbackParameters = new PlaybackParameters(/* speed= */ 1.234f);

    // Change the playback speed and capture the result callback.
    remoteCastPlayer.setPlaybackParameters(playbackParameters);
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    verify(mockListener).onPlaybackParametersChanged(new PlaybackParameters(/* speed= */ 1.234f));

    // The device does not support speed changes and returns unit speed to the result callback.
    when(mockMediaStatus.getPlaybackRate()).thenReturn(1.0d);
    setResultCallbackArgumentCaptor
        .getValue()
        .onResult(mock(RemoteMediaClient.MediaChannelResult.class));
    assertThat(remoteCastPlayer.getPlaybackParameters()).isEqualTo(PlaybackParameters.DEFAULT);
    verify(mockListener).onPlaybackParametersChanged(PlaybackParameters.DEFAULT);
    verifyNoMoreInteractions(mockListener);
  }

  @Test
  public void setPlaybackParameters_whenNoMediaStatusAvailable_isMaskedAndUsedInLoad() {
    startCastSession();
    PlaybackParameters playbackParameters = new PlaybackParameters(/* speed= */ 1.5f);

    remoteCastPlayer.setPlaybackParameters(playbackParameters);
    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.getPlaybackParameters()).isEqualTo(playbackParameters);
    verify(mockRemoteMediaClient, never()).setPlaybackRate(anyDouble(), any());

    remoteCastPlayer.setMediaItem(MediaItem.fromUri("http://www.google.com/video1"));

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getPlaybackRate()).isEqualTo(1.5);
  }

  @Test
  public void setRepeatMode_whenNoMediaStatusAvailable_isMaskedAndUsedInLoad() {
    startCastSession();

    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ONE);
    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ONE);
    verify(mockRemoteMediaClient, never()).queueSetRepeatMode(anyInt(), any());

    remoteCastPlayer.setMediaItem(MediaItem.fromUri("http://www.google.com/video1"));

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getQueueData().getRepeatMode())
        .isEqualTo(MediaStatus.REPEAT_MODE_REPEAT_SINGLE);
  }

  @Test
  public void setRepeatMode_masksRemoteState() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    when(mockRemoteMediaClient.queueSetRepeatMode(anyInt(), any())).thenReturn(mockPendingResult);
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_OFF);

    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ONE);
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ONE);
    verify(mockListener).onRepeatModeChanged(Player.REPEAT_MODE_ONE);

    // There is a status update in the middle, which should be hidden by masking.
    when(mockMediaStatus.getQueueRepeatMode()).thenReturn(MediaStatus.REPEAT_MODE_REPEAT_ALL);
    remoteMediaClientCallback.onStatusUpdated();
    verifyNoMoreInteractions(mockListener);

    // Upon result, the mediaStatus now exposes the new repeat mode.
    when(mockMediaStatus.getQueueRepeatMode()).thenReturn(MediaStatus.REPEAT_MODE_REPEAT_SINGLE);
    setResultCallbackArgumentCaptor
        .getValue()
        .onResult(mock(RemoteMediaClient.MediaChannelResult.class));
    verifyNoMoreInteractions(mockListener);
  }

  @Test
  public void setRepeatMode_updatesUponResultChange() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    when(mockRemoteMediaClient.queueSetRepeatMode(anyInt(), any())).thenReturn(mockPendingResult);

    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ONE);
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ONE);
    verify(mockListener).onRepeatModeChanged(Player.REPEAT_MODE_ONE);

    // There is a status update in the middle, which should be hidden by masking.
    when(mockMediaStatus.getQueueRepeatMode()).thenReturn(MediaStatus.REPEAT_MODE_REPEAT_ALL);
    remoteMediaClientCallback.onStatusUpdated();
    verifyNoMoreInteractions(mockListener);

    // Upon result, the repeat mode is ALL. The state should reflect that.
    setResultCallbackArgumentCaptor
        .getValue()
        .onResult(mock(RemoteMediaClient.MediaChannelResult.class));
    verify(mockListener).onRepeatModeChanged(Player.REPEAT_MODE_ALL);
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ALL);
  }

  @Test
  public void repeatMode_changesOnStatusUpdates() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_OFF);
    when(mockMediaStatus.getQueueRepeatMode()).thenReturn(MediaStatus.REPEAT_MODE_REPEAT_SINGLE);
    remoteMediaClientCallback.onStatusUpdated();
    verify(mockListener).onRepeatModeChanged(Player.REPEAT_MODE_ONE);
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ONE);
  }

  @Test
  public void setVolume_masksRemoteState() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    when(mockRemoteMediaClient.setStreamVolume(anyDouble())).thenReturn(mockPendingResult);
    assertThat(remoteCastPlayer.getVolume()).isEqualTo(1f);

    remoteCastPlayer.setVolume(0.5f);
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    assertThat(remoteCastPlayer.getVolume()).isEqualTo(0.5f);
    verify(mockListener).onVolumeChanged(0.5f);

    // There is a status update in the middle, which should be hidden by masking.
    when(mockMediaStatus.getStreamVolume()).thenReturn(0.75);
    remoteMediaClientCallback.onStatusUpdated();
    verifyNoMoreInteractions(mockListener);

    // Upon result, the mediaStatus now exposes the new volume.
    when(mockMediaStatus.getStreamVolume()).thenReturn(0.5);
    setResultCallbackArgumentCaptor
        .getValue()
        .onResult(mock(RemoteMediaClient.MediaChannelResult.class));
    verifyNoMoreInteractions(mockListener);
  }

  @Test
  public void setVolume_updatesUponResultChange() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    when(mockRemoteMediaClient.setStreamVolume(anyDouble())).thenReturn(mockPendingResult);

    remoteCastPlayer.setVolume(0.5f);
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    assertThat(remoteCastPlayer.getVolume()).isEqualTo(0.5f);
    verify(mockListener).onVolumeChanged(0.5f);

    // There is a status update in the middle, which should be hidden by masking.
    when(mockMediaStatus.getStreamVolume()).thenReturn(0.75);
    remoteMediaClientCallback.onStatusUpdated();
    verifyNoMoreInteractions(mockListener);

    // Upon result, the volume is 0.75. The state should reflect that.
    setResultCallbackArgumentCaptor
        .getValue()
        .onResult(mock(RemoteMediaClient.MediaChannelResult.class));
    verify(mockListener).onVolumeChanged(0.75f);
    assertThat(remoteCastPlayer.getVolume()).isEqualTo(0.75f);
  }

  @Test
  public void volume_changesOnStatusUpdates() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    assertThat(remoteCastPlayer.getVolume()).isEqualTo(1f);
    when(mockMediaStatus.getStreamVolume()).thenReturn(0.75);
    remoteMediaClientCallback.onStatusUpdated();
    verify(mockListener).onVolumeChanged(0.75f);
    assertThat(remoteCastPlayer.getVolume()).isEqualTo(0.75f);
  }

  @Test
  public void mute_withNonZeroVolume_setsVolumeToZero() {
    startCastSession();
    when(mockRemoteMediaClient.setStreamMute(anyBoolean())).thenReturn(mockPendingResult);
    assertThat(remoteCastPlayer.getVolume()).isEqualTo(1f);

    remoteCastPlayer.mute();

    assertThat(remoteCastPlayer.getVolume()).isEqualTo(0f);
    verify(mockListener).onVolumeChanged(0f);
    verify(mockRemoteMediaClient).setStreamMute(true);
  }

  @Test
  public void mute_withZeroVolume_isNoOp() {
    startCastSession();
    when(mockRemoteMediaClient.setStreamVolume(anyDouble())).thenReturn(mockPendingResult);
    remoteCastPlayer.setVolume(0f);
    reset(mockRemoteMediaClient, mockListener);

    remoteCastPlayer.mute();

    assertThat(remoteCastPlayer.getVolume()).isEqualTo(0f);
    verifyNoMoreInteractions(mockRemoteMediaClient, mockListener);
  }

  @Test
  public void unmute_withMutedVolume_restoresPreviousVolume() {
    startCastSession();
    when(mockRemoteMediaClient.setStreamVolume(anyDouble())).thenReturn(mockPendingResult);
    when(mockRemoteMediaClient.setStreamMute(anyBoolean())).thenReturn(mockPendingResult);
    remoteCastPlayer.setVolume(0.5f);
    remoteCastPlayer.mute();
    assertThat(remoteCastPlayer.getVolume()).isEqualTo(0f);
    clearInvocations(mockRemoteMediaClient);

    remoteCastPlayer.unmute();

    assertThat(remoteCastPlayer.getVolume()).isEqualTo(0.5f);
    verify(mockRemoteMediaClient).setStreamMute(false);
    verify(mockRemoteMediaClient).setStreamVolume(0.5);
  }

  @Test
  public void unmute_afterSetVolumeToZero_restoresPreviousVolume() {
    startCastSession();
    when(mockRemoteMediaClient.setStreamVolume(anyDouble())).thenReturn(mockPendingResult);
    when(mockRemoteMediaClient.setStreamMute(anyBoolean())).thenReturn(mockPendingResult);
    remoteCastPlayer.setVolume(0.5f);
    remoteCastPlayer.setVolume(0f);
    clearInvocations(mockRemoteMediaClient);

    remoteCastPlayer.unmute();

    assertThat(remoteCastPlayer.getVolume()).isEqualTo(0.5f);
    verify(mockRemoteMediaClient).setStreamMute(false);
    verify(mockRemoteMediaClient).setStreamVolume(0.5);
  }

  @Test
  public void stressTest_rapidVolumeChangesAndMuteUnmute_stateStaysConsistent() {
    startCastSession();
    when(mockRemoteMediaClient.setStreamVolume(anyDouble())).thenReturn(mockPendingResult);
    when(mockRemoteMediaClient.setStreamMute(anyBoolean())).thenReturn(mockPendingResult);

    float[] targetVolumes = new float[] {0.8f, 0.3f, 0.0f, 0.6f, 0.0f, 1.0f, 0.2f};
    for (int i = 0; i < 50; i++) {
      float targetVol = targetVolumes[i % targetVolumes.length];
      remoteCastPlayer.setVolume(targetVol);

      if (targetVol == 0f) {
        assertThat(remoteCastPlayer.getVolume()).isEqualTo(0f);
        remoteCastPlayer.unmute();
        assertThat(remoteCastPlayer.getVolume()).isGreaterThan(0f);
      } else if (i % 3 == 0) {
        remoteCastPlayer.mute();
        assertThat(remoteCastPlayer.getVolume()).isEqualTo(0f);
        remoteCastPlayer.unmute();
        assertThat(remoteCastPlayer.getVolume()).isEqualTo(targetVol);
      } else {
        assertThat(remoteCastPlayer.getVolume()).isEqualTo(targetVol);
      }
    }
  }

  @Test
  public void unmute_withNonZeroVolume_isNoOp() {
    startCastSession();
    when(mockRemoteMediaClient.setStreamVolume(anyDouble())).thenReturn(mockPendingResult);
    remoteCastPlayer.setVolume(0.5f);
    reset(mockRemoteMediaClient, mockListener);

    remoteCastPlayer.unmute();

    assertThat(remoteCastPlayer.getVolume()).isEqualTo(0.5f);
    verifyNoMoreInteractions(mockRemoteMediaClient, mockListener);
  }

  @Test
  public void onStatusUpdated_withMediaTracks_updatesPlayerTracks() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    MediaTrack audioTrack = new MediaTrack.Builder(1, MediaTrack.TYPE_AUDIO).build();
    MediaTrack videoTrack = new MediaTrack.Builder(2, MediaTrack.TYPE_VIDEO).build();
    MediaTrack textTrack = new MediaTrack.Builder(3, MediaTrack.TYPE_TEXT).build();
    List<MediaTrack> mediaTracks = Arrays.asList(audioTrack, videoTrack, textTrack);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaStatus.getActiveTrackIds()).thenReturn(new long[] {1, 2});

    remoteMediaClientCallback.onStatusUpdated();

    Tracks tracks = remoteCastPlayer.getCurrentTracks();
    assertThat(tracks.getGroups()).hasSize(3);
    assertThat(tracks.getGroups().get(0).getType()).isEqualTo(C.TRACK_TYPE_AUDIO);
    assertThat(tracks.getGroups().get(0).isSelected()).isTrue();
    assertThat(tracks.getGroups().get(1).getType()).isEqualTo(C.TRACK_TYPE_VIDEO);
    assertThat(tracks.getGroups().get(1).isSelected()).isTrue();
    assertThat(tracks.getGroups().get(2).getType()).isEqualTo(C.TRACK_TYPE_TEXT);
    assertThat(tracks.getGroups().get(2).isSelected()).isFalse();
  }

  @Test
  public void onStatusUpdated_withGenericMimeType_usesCastTrackTypeToGenerateTrackGroup() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    TrackSelectionParameters.Builder selectionParametersBuilder =
        remoteCastPlayer.getTrackSelectionParameters().buildUpon();
    remoteCastPlayer.setTrackSelectionParameters(
        selectionParametersBuilder.setSelectTextByDefault(true).build());
    MediaTrack textTrack =
        new MediaTrack.Builder(1, MediaTrack.TYPE_TEXT)
            .setContentType(MimeTypes.APPLICATION_MP4)
            .build();
    List<MediaTrack> mediaTracks = Collections.singletonList(textTrack);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaStatus.getActiveTrackIds()).thenReturn(new long[] {1});

    remoteMediaClientCallback.onStatusUpdated();

    Tracks tracks = remoteCastPlayer.getCurrentTracks();
    assertThat(tracks.getGroups()).hasSize(1);
    assertThat(tracks.getGroups().get(0).getType()).isEqualTo(C.TRACK_TYPE_TEXT);
    assertThat(tracks.getGroups().get(0).isSelected()).isTrue();
  }

  @Test
  public void setMediaItems_callsRemoteMediaClient() {
    startCastSession();
    List<MediaItem> mediaItems = new ArrayList<>();
    String uri1 = "http://www.google.com/video1";
    String uri2 = "http://www.google.com/video2";
    mediaItems.add(
        new MediaItem.Builder().setUri(uri1).setMimeType(MimeTypes.APPLICATION_MPD).build());
    mediaItems.add(
        new MediaItem.Builder().setUri(uri2).setMimeType(MimeTypes.APPLICATION_MP4).build());

    remoteCastPlayer.setMediaItems(mediaItems, /* startIndex= */ 1, /* startPositionMs= */ 2000L);

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    MediaLoadRequestData mediaLoadRequestData = loadArgumentCaptor.getValue();
    MediaQueueData queueData = mediaLoadRequestData.getQueueData();
    assertThat(queueData.getStartIndex()).isEqualTo(1);
    assertThat(queueData.getStartTime()).isEqualTo(2000L);
    List<MediaQueueItem> mediaQueueItems = queueData.getItems();
    assertThat(mediaLoadRequestData.getMediaInfo()).isEqualTo(mediaQueueItems.get(1).getMedia());
    assertThat(mediaQueueItems.get(0).getMedia().getContentId()).isEqualTo(uri1);
    assertThat(mediaQueueItems.get(1).getMedia().getContentId()).isEqualTo(uri2);
  }

  @Test
  public void setMediaItems_doNotReset_callsRemoteMediaClient() {
    startCastSession();
    MediaItem.Builder builder = new MediaItem.Builder();
    List<MediaItem> mediaItems = new ArrayList<>();
    String uri1 = "http://www.google.com/video1";
    String uri2 = "http://www.google.com/video2";
    mediaItems.add(builder.setUri(uri1).setMimeType(MimeTypes.APPLICATION_MPD).build());
    mediaItems.add(builder.setUri(uri2).setMimeType(MimeTypes.APPLICATION_MP4).build());
    int startWindowIndex = C.INDEX_UNSET;
    long startPositionMs = 2000L;

    remoteCastPlayer.setMediaItems(mediaItems, startWindowIndex, startPositionMs);

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    MediaLoadRequestData mediaLoadRequestData = loadArgumentCaptor.getValue();
    MediaQueueData queueData = mediaLoadRequestData.getQueueData();
    assertThat(queueData.getStartIndex()).isEqualTo(0);
    assertThat(queueData.getStartTime()).isEqualTo(0);
    List<MediaQueueItem> mediaQueueItems = queueData.getItems();
    assertThat(mediaLoadRequestData.getMediaInfo()).isEqualTo(mediaQueueItems.get(0).getMedia());
    assertThat(mediaQueueItems.get(0).getMedia().getContentId()).isEqualTo(uri1);
    assertThat(mediaQueueItems.get(1).getMedia().getContentId()).isEqualTo(uri2);
  }

  @Test
  public void setMediaItems_attachesSyntheticIdsToDispatchedQueueItems() throws Exception {
    startCastSession();
    ImmutableList<MediaItem> mediaItems =
        ImmutableList.of(
            new MediaItem.Builder().setUri("http://www.google.com/video1").build(),
            new MediaItem.Builder().setUri("http://www.google.com/video2").build());

    remoteCastPlayer.setMediaItems(mediaItems);

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    MediaLoadRequestData mediaLoadRequestData = loadArgumentCaptor.getValue();
    List<MediaQueueItem> queueItems = mediaLoadRequestData.getQueueData().getItems();
    assertThat(queueItems).hasSize(2);
    for (MediaQueueItem queueItem : queueItems) {
      JSONObject customData = queueItem.getMedia().getCustomData();
      assertThat(customData).isNotNull();
      assertThat(customData.getString("m3-syntheticId")).isNotEmpty();
    }
  }

  @Test
  public void setMediaItems_replaceExistingPlaylist_notifiesMediaItemTransition() {
    startCastSession();
    List<MediaItem> firstPlaylist = new ArrayList<>();
    String uri1 = "http://www.google.com/video1";
    String uri2 = "http://www.google.com/video2";
    firstPlaylist.add(
        new MediaItem.Builder().setUri(uri1).setMimeType(MimeTypes.APPLICATION_MPD).build());
    firstPlaylist.add(
        new MediaItem.Builder().setUri(uri2).setMimeType(MimeTypes.APPLICATION_MP4).build());
    ImmutableList<MediaItem> secondPlaylist =
        ImmutableList.of(
            new MediaItem.Builder()
                .setUri(Uri.EMPTY)
                .setMimeType(MimeTypes.APPLICATION_MPD)
                .build());

    remoteCastPlayer.setMediaItems(
        firstPlaylist, /* startIndex= */ 1, /* startPositionMs= */ 2000L);
    updateTimeLine(
        firstPlaylist, /* mediaQueueItemIds= */ new int[] {1, 2}, /* currentItemId= */ 2);
    // Replacing existing playlist.
    remoteCastPlayer.setMediaItems(
        secondPlaylist, /* startIndex= */ 0, /* startPositionMs= */ 1000L);
    updateTimeLine(secondPlaylist, /* mediaQueueItemIds= */ new int[] {3}, /* currentItemId= */ 3);

    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder
        .verify(mockListener)
        .onMediaItemTransition(
            eq(firstPlaylist.get(1)), eq(MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    inOrder
        .verify(mockListener)
        .onMediaItemTransition(
            eq(secondPlaylist.get(0)), eq(MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    inOrder.verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
  }

  @SuppressWarnings("deprecation") // Verifies deprecated callback being called correctly.
  @Test
  public void setMediaItems_replaceExistingPlaylist_notifiesPositionDiscontinuity() {
    startCastSession();
    List<MediaItem> firstPlaylist = new ArrayList<>();
    String uri1 = "http://www.google.com/video1";
    String uri2 = "http://www.google.com/video2";
    firstPlaylist.add(
        new MediaItem.Builder().setUri(uri1).setMimeType(MimeTypes.APPLICATION_MPD).build());
    firstPlaylist.add(
        new MediaItem.Builder().setUri(uri2).setMimeType(MimeTypes.APPLICATION_MP4).build());
    ImmutableList<MediaItem> secondPlaylist =
        ImmutableList.of(
            new MediaItem.Builder()
                .setUri(Uri.EMPTY)
                .setMimeType(MimeTypes.APPLICATION_MPD)
                .build());

    remoteCastPlayer.setMediaItems(
        firstPlaylist, /* startIndex= */ 1, /* startPositionMs= */ 2000L);
    updateTimeLine(
        firstPlaylist,
        /* mediaQueueItemIds= */ new int[] {1, 2},
        /* currentItemId= */ 2,
        /* streamTypes= */ new int[] {
          MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED
        },
        /* durationsMs= */ new long[] {20_000, 20_000},
        /* positionMs= */ 2000L,
        /* notifyStatusUpdate= */ true);
    // Replacing existing playlist.
    Object oldUid = remoteCastPlayer.getCurrentTimeline().getWindow(1, new Timeline.Window()).uid;
    remoteCastPlayer.setMediaItems(
        secondPlaylist, /* startIndex= */ 0, /* startPositionMs= */ 1000L);
    updateTimeLine(
        secondPlaylist,
        /* mediaQueueItemIds= */ new int[] {3},
        /* currentItemId= */ 3,
        /* streamTypes= */ new int[] {MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {20_000},
        /* positionMs= */ 1000L,
        /* notifyStatusUpdate= */ true);
    Object newUid = remoteCastPlayer.getCurrentTimeline().getWindow(0, new Timeline.Window()).uid;

    Player.PositionInfo oldPosition =
        new Player.PositionInfo(
            /* windowUid= */ oldUid,
            /* mediaItemIndex= */ 1,
            firstPlaylist.get(1),
            /* periodUid= */ oldUid,
            /* periodIndex= */ 1,
            /* positionMs= */ 2000,
            /* contentPositionMs= */ 2000,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo newPosition =
        new Player.PositionInfo(
            /* windowUid= */ newUid,
            /* mediaItemIndex= */ 0,
            secondPlaylist.get(0),
            /* periodUid= */ newUid,
            /* periodIndex= */ 0,
            /* positionMs= */ 1000,
            /* contentPositionMs= */ 1000,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder.verify(mockListener).onPositionDiscontinuity(eq(DISCONTINUITY_REASON_REMOVE));
    inOrder
        .verify(mockListener)
        .onPositionDiscontinuity(eq(oldPosition), eq(newPosition), eq(DISCONTINUITY_REASON_REMOVE));
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(anyInt());
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
  }

  @Test
  public void addMediaItems_whenTimelineIsEmpty_callsLoadOnRemoteMediaClient() {
    startCastSession();
    MediaItem.Builder builder = new MediaItem.Builder();
    List<MediaItem> mediaItems = new ArrayList<>();
    String uri1 = "http://www.google.com/video1";
    String uri2 = "http://www.google.com/video2";
    mediaItems.add(builder.setUri(uri1).setMimeType(MimeTypes.APPLICATION_MPD).build());
    mediaItems.add(builder.setUri(uri2).setMimeType(MimeTypes.APPLICATION_MP4).build());

    remoteCastPlayer.addMediaItems(mediaItems);

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    verify(mockRemoteMediaClient, never()).queueInsertItems(any(), anyInt(), any());
    MediaLoadRequestData mediaLoadRequestData = loadArgumentCaptor.getValue();
    MediaQueueData queueData = mediaLoadRequestData.getQueueData();
    assertThat(queueData.getStartIndex()).isEqualTo(0);
    assertThat(queueData.getStartTime()).isEqualTo(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED);
    assertThat(mediaLoadRequestData.getCurrentTime())
        .isEqualTo(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED);
    List<MediaQueueItem> mediaQueueItems = queueData.getItems();
    assertThat(mediaQueueItems).hasSize(2);
    assertThat(mediaLoadRequestData.getMediaInfo()).isEqualTo(mediaQueueItems.get(0).getMedia());
    assertThat(mediaQueueItems.get(0).getMedia().getContentId()).isEqualTo(uri1);
    assertThat(mediaQueueItems.get(1).getMedia().getContentId()).isEqualTo(uri2);
  }

  @Test
  public void addMediaItems_callsRemoteMediaClient() {
    startCastSession();
    int[] initialIds = createMediaQueueItemIds(/* numberOfIds= */ 1);
    addMediaItemsAndUpdateTimeline(createMediaItems(initialIds), initialIds);
    MediaItem.Builder builder = new MediaItem.Builder();
    List<MediaItem> mediaItems = new ArrayList<>();
    String uri1 = "http://www.google.com/video1";
    String uri2 = "http://www.google.com/video2";
    mediaItems.add(builder.setUri(uri1).setMimeType(MimeTypes.APPLICATION_MPD).build());
    mediaItems.add(builder.setUri(uri2).setMimeType(MimeTypes.APPLICATION_MP4).build());

    remoteCastPlayer.addMediaItems(mediaItems);

    verify(mockRemoteMediaClient)
        .queueInsertItems(
            queueItemsArgumentCaptor.capture(), eq(MediaQueueItem.INVALID_ITEM_ID), any());
    MediaQueueItem[] mediaQueueItems = queueItemsArgumentCaptor.getValue();
    assertThat(mediaQueueItems[0].getMedia().getContentId()).isEqualTo(uri1);
    assertThat(mediaQueueItems[1].getMedia().getContentId()).isEqualTo(uri2);
  }

  @Test
  public void addMediaItems_insertAtIndex_callsRemoteMediaClient() {
    startCastSession();
    int[] mediaQueueItemIds = createMediaQueueItemIds(/* numberOfIds= */ 2);
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    // Add two items.
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);
    String uri = "http://www.google.com/video3";
    MediaItem anotherMediaItem =
        new MediaItem.Builder().setUri(uri).setMimeType(MimeTypes.APPLICATION_MPD).build();
    int index = 1;
    List<MediaItem> newPlaylist = Collections.singletonList(anotherMediaItem);

    // Add another on position 1
    remoteCastPlayer.addMediaItems(index, newPlaylist);
    updateTimeLine(newPlaylist, /* mediaQueueItemIds= */ new int[] {123}, /* currentItemId= */ 1);

    verify(mockRemoteMediaClient)
        .queueInsertItems(queueItemsArgumentCaptor.capture(), anyInt(), any());
    MediaQueueItem insertedItem = queueItemsArgumentCaptor.getValue()[0];
    assertThat(mediaItemConverter.toMediaItem(insertedItem)).isEqualTo(anotherMediaItem);
    Timeline.Window currentWindow =
        remoteCastPlayer
            .getCurrentTimeline()
            .getWindow(remoteCastPlayer.getCurrentMediaItemIndex(), new Timeline.Window());
    assertThat(currentWindow.uid).isNotNull();
    assertThat(currentWindow.mediaItem).isEqualTo(anotherMediaItem);
  }

  @Test
  public void moveMediaItem_callsRemoteMediaClient() {
    startCastSession();
    int[] mediaQueueItemIds = createMediaQueueItemIds(/* numberOfIds= */ 5);
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);

    remoteCastPlayer.moveMediaItem(/* currentIndex= */ 1, /* newIndex= */ 2);

    verify(mockRemoteMediaClient)
        .queueReorderItems(new int[] {2}, /* insertBeforeItemId= */ 4, /* customData= */ null);
  }

  @Test
  public void moveMediaItem_toBegin_callsRemoteMediaClient() {
    startCastSession();
    int[] mediaQueueItemIds = createMediaQueueItemIds(/* numberOfIds= */ 5);
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);

    remoteCastPlayer.moveMediaItem(/* currentIndex= */ 1, /* newIndex= */ 0);

    verify(mockRemoteMediaClient)
        .queueReorderItems(new int[] {2}, /* insertBeforeItemId= */ 1, /* customData= */ null);
  }

  @Test
  public void moveMediaItem_toEnd_callsRemoteMediaClient() {
    startCastSession();
    int[] mediaQueueItemIds = createMediaQueueItemIds(/* numberOfIds= */ 5);
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);

    remoteCastPlayer.moveMediaItem(/* currentIndex= */ 1, /* newIndex= */ 4);

    verify(mockRemoteMediaClient)
        .queueReorderItems(
            new int[] {2},
            /* insertBeforeItemId= */ MediaQueueItem.INVALID_ITEM_ID,
            /* customData= */ null);
  }

  @Test
  public void moveMediaItems_callsRemoteMediaClient() {
    startCastSession();
    int[] mediaQueueItemIds = createMediaQueueItemIds(/* numberOfIds= */ 5);
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);

    remoteCastPlayer.moveMediaItems(/* fromIndex= */ 0, /* toIndex= */ 3, /* newIndex= */ 1);

    verify(mockRemoteMediaClient)
        .queueReorderItems(
            new int[] {1, 2, 3}, /* insertBeforeItemId= */ 5, /* customData= */ null);
  }

  @Test
  public void moveMediaItems_toBeginning_callsRemoteMediaClient() {
    startCastSession();
    int[] mediaQueueItemIds = createMediaQueueItemIds(/* numberOfIds= */ 5);
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);

    remoteCastPlayer.moveMediaItems(/* fromIndex= */ 1, /* toIndex= */ 4, /* newIndex= */ 0);

    verify(mockRemoteMediaClient)
        .queueReorderItems(
            new int[] {2, 3, 4}, /* insertBeforeItemId= */ 1, /* customData= */ null);
  }

  @Test
  public void moveMediaItems_toEnd_callsRemoteMediaClient() {
    startCastSession();
    int[] mediaQueueItemIds = createMediaQueueItemIds(/* numberOfIds= */ 5);
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);

    remoteCastPlayer.moveMediaItems(/* fromIndex= */ 0, /* toIndex= */ 2, /* newIndex= */ 3);

    verify(mockRemoteMediaClient)
        .queueReorderItems(
            new int[] {1, 2},
            /* insertBeforeItemId= */ MediaQueueItem.INVALID_ITEM_ID,
            /* customData= */ null);
  }

  @Test
  public void moveMediaItems_noItems_doesNotCallRemoteMediaClient() {
    startCastSession();
    int[] mediaQueueItemIds = createMediaQueueItemIds(/* numberOfIds= */ 5);
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);

    remoteCastPlayer.moveMediaItems(/* fromIndex= */ 1, /* toIndex= */ 1, /* newIndex= */ 0);

    verify(mockRemoteMediaClient, never()).queueReorderItems(any(), anyInt(), any());
  }

  @Test
  public void moveMediaItems_noMove_doesNotCallRemoteMediaClient() {
    startCastSession();
    int[] mediaQueueItemIds = createMediaQueueItemIds(/* numberOfIds= */ 5);
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);

    remoteCastPlayer.moveMediaItems(/* fromIndex= */ 1, /* toIndex= */ 3, /* newIndex= */ 1);

    verify(mockRemoteMediaClient, never()).queueReorderItems(any(), anyInt(), any());
  }

  @Test
  public void removeMediaItems_callsRemoteMediaClient() {
    startCastSession();
    int[] mediaQueueItemIds = createMediaQueueItemIds(/* numberOfIds= */ 5);
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);

    remoteCastPlayer.removeMediaItems(/* fromIndex= */ 1, /* toIndex= */ 4);

    verify(mockRemoteMediaClient).queueRemoveItems(new int[] {2, 3, 4}, /* customData= */ null);
  }

  @Test
  public void clearMediaItems_callsRemoteMediaClient() {
    startCastSession();
    int[] mediaQueueItemIds = createMediaQueueItemIds(/* numberOfIds= */ 5);
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);

    remoteCastPlayer.clearMediaItems();

    verify(mockRemoteMediaClient)
        .queueRemoveItems(new int[] {1, 2, 3, 4, 5}, /* customData= */ null);
  }

  @Test
  public void replaceMediaItems_callsRemoteMediaClient() {
    startCastSession();
    int[] mediaQueueItemIds = createMediaQueueItemIds(/* numberOfIds= */ 2);
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    // Add two items.
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);
    String uri = "http://www.google.com/video3";
    MediaItem anotherMediaItem =
        new MediaItem.Builder().setUri(uri).setMimeType(MimeTypes.APPLICATION_MPD).build();
    ImmutableList<MediaItem> newPlaylist = ImmutableList.of(mediaItems.get(0), anotherMediaItem);

    // Replace item at position 1.
    remoteCastPlayer.replaceMediaItems(
        /* fromIndex= */ 1, /* toIndex= */ 2, ImmutableList.of(anotherMediaItem));
    updateTimeLine(
        ImmutableList.of(mediaItems.get(0), mediaItems.get(1), anotherMediaItem),
        /* mediaQueueItemIds= */ new int[] {mediaQueueItemIds[0], mediaQueueItemIds[1], 123},
        /* currentItemId= */ 123);
    updateTimeLine(
        newPlaylist,
        /* mediaQueueItemIds= */ new int[] {mediaQueueItemIds[0], 123},
        /* currentItemId= */ 123);

    verify(mockRemoteMediaClient)
        .queueInsertItems(queueItemsArgumentCaptor.capture(), anyInt(), any());
    verify(mockRemoteMediaClient).queueRemoveItems(new int[] {2}, /* customData= */ null);
    MediaQueueItem insertedItem = queueItemsArgumentCaptor.getValue()[0];
    assertThat(mediaItemConverter.toMediaItem(insertedItem)).isEqualTo(anotherMediaItem);
    Timeline.Window currentWindow =
        remoteCastPlayer
            .getCurrentTimeline()
            .getWindow(remoteCastPlayer.getCurrentMediaItemIndex(), new Timeline.Window());
    assertThat(currentWindow.uid).isNotNull();
    assertThat(currentWindow.mediaItem).isEqualTo(anotherMediaItem);
  }

  @SuppressWarnings("ConstantConditions")
  @Test
  public void addMediaItems_fillsTimeline() {
    startCastSession();
    Timeline.Window window = new Timeline.Window();
    int[] mediaQueueItemIds = createMediaQueueItemIds(/* numberOfIds= */ 5);
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);

    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);

    Timeline currentTimeline = remoteCastPlayer.getCurrentTimeline();
    for (int i = 0; i < mediaItems.size(); i++) {
      assertThat(currentTimeline.getWindow(/* windowIndex= */ i, window).mediaItem)
          .isEqualTo(mediaItems.get(i));
    }
  }

  @Test
  public void addMediaItems_notifiesMediaItemTransition() {
    startCastSession();
    MediaItem mediaItem = createMediaItem(/* mediaQueueItemId= */ 1);
    List<MediaItem> mediaItems = ImmutableList.of(mediaItem);
    int[] mediaQueueItemIds = new int[] {1};

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);

    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder
        .verify(mockListener)
        .onMediaItemTransition(
            eq(mediaItem), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    inOrder.verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
  }

  @Test
  public void clearMediaItems_notifiesMediaItemTransition() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1, 2};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
    remoteCastPlayer.clearMediaItems();
    updateTimeLine(
        /* mediaItems= */ ImmutableList.of(),
        /* mediaQueueItemIds= */ new int[0],
        /* currentItemId= */ C.INDEX_UNSET);

    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder
        .verify(mockListener)
        .onMediaItemTransition(
            eq(mediaItems.get(0)), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    inOrder
        .verify(mockListener)
        .onMediaItemTransition(
            /* mediaItem= */ null, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED);
    inOrder.verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
  }

  @Test
  @SuppressWarnings("deprecation") // Mocks deprecated method used by the CastPlayer.
  public void clearMediaItems_notifiesPositionDiscontinuity() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1, 2};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        /* currentItemId= */ 1,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {20_000L, 30_000L},
        /* positionMs= */ 1234,
        /* notifyStatusUpdate= */ true);
    Object oldUid = remoteCastPlayer.getCurrentTimeline().getWindow(0, new Timeline.Window()).uid;
    remoteCastPlayer.clearMediaItems();
    updateTimeLine(
        /* mediaItems= */ ImmutableList.of(),
        /* mediaQueueItemIds= */ new int[0],
        /* currentItemId= */ C.INDEX_UNSET,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {20_000L},
        /* positionMs= */ 0,
        /* notifyStatusUpdate= */ true);

    Player.PositionInfo oldPosition =
        new Player.PositionInfo(
            /* windowUid= */ oldUid,
            /* mediaItemIndex= */ 0,
            mediaItems.get(0),
            /* periodUid= */ oldUid,
            /* periodIndex= */ 0,
            /* positionMs= */ 1234,
            /* contentPositionMs= */ 1234,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo newPosition =
        new Player.PositionInfo(
            /* windowUid= */ null,
            /* mediaItemIndex= */ 0,
            /* mediaItem= */ null,
            /* periodUid= */ null,
            /* periodIndex= */ 0,
            /* positionMs= */ 0,
            /* contentPositionMs= */ 0,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder.verify(mockListener).onPositionDiscontinuity(eq(Player.DISCONTINUITY_REASON_REMOVE));
    inOrder
        .verify(mockListener)
        .onPositionDiscontinuity(
            eq(oldPosition), eq(newPosition), eq(Player.DISCONTINUITY_REASON_REMOVE));
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(anyInt());
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
  }

  @Test
  public void removeCurrentMediaItem_notifiesMediaItemTransition() {
    startCastSession();
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    List<MediaItem> mediaItems = ImmutableList.of(mediaItem1, mediaItem2);
    int[] mediaQueueItemIds = new int[] {1, 2};

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
    remoteCastPlayer.removeMediaItem(/* index= */ 0);
    // Update with the new timeline after removal.
    updateTimeLine(
        ImmutableList.of(mediaItem2),
        /* mediaQueueItemIds= */ new int[] {2},
        /* currentItemId= */ 2);

    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder
        .verify(mockListener, times(2))
        .onMediaItemTransition(
            mediaItemCaptor.capture(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    inOrder.verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
    assertThat(mediaItemCaptor.getAllValues().get(0)).isEqualTo(mediaItem1);
    assertThat(mediaItemCaptor.getAllValues().get(1)).isEqualTo(mediaItem2);
  }

  @Test
  @SuppressWarnings("deprecation") // Mocks deprecated method used by the CastPlayer.
  public void removeCurrentMediaItem_notifiesPositionDiscontinuity() {
    startCastSession();
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    List<MediaItem> mediaItems = ImmutableList.of(mediaItem1, mediaItem2);
    int[] mediaQueueItemIds = new int[] {1, 2};

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        /* currentItemId= */ 1,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {20_000L, 30_000L},
        /* positionMs= */ 1234,
        /* notifyStatusUpdate= */ true);
    Object oldUid = remoteCastPlayer.getCurrentTimeline().getWindow(0, new Timeline.Window()).uid;
    Object newUid = remoteCastPlayer.getCurrentTimeline().getWindow(1, new Timeline.Window()).uid;
    remoteCastPlayer.removeMediaItem(/* index= */ 0);
    // Update with the new timeline after removal.
    updateTimeLine(
        ImmutableList.of(mediaItem2),
        /* mediaQueueItemIds= */ new int[] {2},
        /* currentItemId= */ 2,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {20_000L},
        /* positionMs= */ 0,
        /* notifyStatusUpdate= */ true);

    Player.PositionInfo oldPosition =
        new Player.PositionInfo(
            /* windowUid= */ oldUid,
            /* mediaItemIndex= */ 0,
            mediaItem1,
            /* periodUid= */ oldUid,
            /* periodIndex= */ 0,
            /* positionMs= */ 1234,
            /* contentPositionMs= */ 1234,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo newPosition =
        new Player.PositionInfo(
            /* windowUid= */ newUid,
            /* mediaItemIndex= */ 0,
            mediaItem2,
            /* periodUid= */ newUid,
            /* periodIndex= */ 0,
            /* positionMs= */ 0,
            /* contentPositionMs= */ 0,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder.verify(mockListener).onPositionDiscontinuity(eq(Player.DISCONTINUITY_REASON_REMOVE));
    inOrder
        .verify(mockListener)
        .onPositionDiscontinuity(
            eq(oldPosition), eq(newPosition), eq(Player.DISCONTINUITY_REASON_REMOVE));
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(anyInt());
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
  }

  @Test
  public void removeCurrentMediaItem_byRemoteClient_notifiesMediaItemTransition() {
    startCastSession();
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    List<MediaItem> mediaItems = ImmutableList.of(mediaItem1, mediaItem2);

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, new int[] {1, 2}, /* currentItemId= */ 1);
    // Update with the new timeline after removal on the device.
    updateTimeLine(
        ImmutableList.of(mediaItem2),
        /* mediaQueueItemIds= */ new int[] {2},
        /* currentItemId= */ 2);

    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder
        .verify(mockListener, times(2))
        .onMediaItemTransition(
            mediaItemCaptor.capture(), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    inOrder.verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
    List<MediaItem> capturedMediaItems = mediaItemCaptor.getAllValues();
    assertThat(capturedMediaItems.get(0)).isEqualTo(mediaItem1);
    assertThat(capturedMediaItems.get(1)).isEqualTo(mediaItem2);
  }

  @Test
  @SuppressWarnings("deprecation") // Mocks deprecated method used by the CastPlayer.
  public void removeCurrentMediaItem_byRemoteClient_notifiesPositionDiscontinuity() {
    startCastSession();
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    List<MediaItem> mediaItems = ImmutableList.of(mediaItem1, mediaItem2);

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(
        mediaItems,
        new int[] {1, 2},
        /* currentItemId= */ 1,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {20_000L, 30_000L},
        /* positionMs= */ 1234,
        /* notifyStatusUpdate= */ true);
    Object oldUid = remoteCastPlayer.getCurrentTimeline().getWindow(0, new Timeline.Window()).uid;
    Object newUid = remoteCastPlayer.getCurrentTimeline().getWindow(1, new Timeline.Window()).uid;
    // Update with the new timeline after removal on the device.
    updateTimeLine(
        ImmutableList.of(mediaItem2),
        /* mediaQueueItemIds= */ new int[] {2},
        /* currentItemId= */ 2,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {30_000L},
        /* positionMs= */ 0,
        /* notifyStatusUpdate= */ true);

    Player.PositionInfo oldPosition =
        new Player.PositionInfo(
            /* windowUid= */ oldUid,
            /* mediaItemIndex= */ 0,
            mediaItem1,
            /* periodUid= */ oldUid,
            /* periodIndex= */ 0,
            /* positionMs= */ 0, // position at which we receive the timeline change
            /* contentPositionMs= */ 0, // position at which we receive the timeline change
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo newPosition =
        new Player.PositionInfo(
            /* windowUid= */ newUid,
            /* mediaItemIndex= */ 0,
            mediaItem2,
            /* periodUid= */ newUid,
            /* periodIndex= */ 0,
            /* positionMs= */ 0,
            /* contentPositionMs= */ 0,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder.verify(mockListener).onPositionDiscontinuity(eq(Player.DISCONTINUITY_REASON_REMOVE));
    inOrder
        .verify(mockListener)
        .onPositionDiscontinuity(
            eq(oldPosition), eq(newPosition), eq(Player.DISCONTINUITY_REASON_REMOVE));
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(anyInt());
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
  }

  @Test
  public void removeNonCurrentMediaItem_doesNotNotifyMediaItemTransition() {
    startCastSession();
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    List<MediaItem> mediaItems = ImmutableList.of(mediaItem1, mediaItem2);
    int[] mediaQueueItemIds = new int[] {1, 2};

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
    remoteCastPlayer.removeMediaItem(/* index= */ 1);
    updateTimeLine(
        ImmutableList.of(mediaItem1),
        /* mediaQueueItemIds= */ new int[] {1},
        /* currentItemId= */ 1);

    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder
        .verify(mockListener)
        .onMediaItemTransition(
            eq(mediaItem1), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    inOrder.verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
  }

  @Test
  @SuppressWarnings("deprecation") // Mocks deprecated method used by the CastPlayer.
  public void removeNonCurrentMediaItem_doesNotNotifyPositionDiscontinuity() {
    startCastSession();
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    List<MediaItem> mediaItems = ImmutableList.of(mediaItem1, mediaItem2);
    int[] mediaQueueItemIds = new int[] {1, 2};

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
    remoteCastPlayer.removeMediaItem(/* index= */ 1);
    updateTimeLine(
        ImmutableList.of(mediaItem1),
        /* mediaQueueItemIds= */ new int[] {1},
        /* currentItemId= */ 1);

    verify(mockListener, never()).onPositionDiscontinuity(anyInt());
    verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
  }

  @Test
  public void seekTo_otherWindow_notifiesMediaItemTransition() {
    startCastSession();
    when(mockRemoteMediaClient.queueJumpToItem(anyInt(), anyLong(), eq(null)))
        .thenReturn(mockPendingResult);
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    List<MediaItem> mediaItems = ImmutableList.of(mediaItem1, mediaItem2);
    int[] mediaQueueItemIds = new int[] {1, 2};

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
    MediaMetadata firstMediaMetadata = remoteCastPlayer.getMediaMetadata();
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 1234);
    MediaMetadata secondMediaMetadata = remoteCastPlayer.getMediaMetadata();

    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder
        .verify(mockListener)
        .onMediaItemTransition(
            eq(mediaItem1), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    inOrder
        .verify(mockListener)
        .onMediaItemTransition(eq(mediaItem2), eq(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK));
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    assertThat(firstMediaMetadata).isEqualTo(mediaItem1.mediaMetadata);
    assertThat(secondMediaMetadata).isEqualTo(mediaItem2.mediaMetadata);
  }

  @Test
  @SuppressWarnings("deprecation") // Mocks deprecated method used by the CastPlayer.
  public void seekTo_otherWindow_notifiesPositionDiscontinuity() {
    startCastSession();
    when(mockRemoteMediaClient.queueJumpToItem(anyInt(), anyLong(), eq(null)))
        .thenReturn(mockPendingResult);
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    List<MediaItem> mediaItems = ImmutableList.of(mediaItem1, mediaItem2);
    int[] mediaQueueItemIds = new int[] {1, 2};

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
    Timeline timeline = remoteCastPlayer.getCurrentTimeline();
    Object oldUid = timeline.getWindow(0, new Timeline.Window()).uid;
    Object newUid = timeline.getWindow(1, new Timeline.Window()).uid;
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 1234);

    Player.PositionInfo oldPosition =
        new Player.PositionInfo(
            /* windowUid= */ oldUid,
            /* mediaItemIndex= */ 0,
            mediaItem1,
            /* periodUid= */ oldUid,
            /* periodIndex= */ 0,
            /* positionMs= */ 0,
            /* contentPositionMs= */ 0,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo newPosition =
        new Player.PositionInfo(
            /* windowUid= */ newUid,
            /* mediaItemIndex= */ 1,
            mediaItem2,
            /* periodUid= */ newUid,
            /* periodIndex= */ 1,
            /* positionMs= */ 1234,
            /* contentPositionMs= */ 1234,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder.verify(mockListener).onPositionDiscontinuity(eq(Player.DISCONTINUITY_REASON_SEEK));
    inOrder
        .verify(mockListener)
        .onPositionDiscontinuity(
            eq(oldPosition), eq(newPosition), eq(Player.DISCONTINUITY_REASON_SEEK));
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(anyInt());
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
  }

  @Test
  public void seekTo_sameWindow_doesNotNotifyMediaItemTransition() {
    startCastSession();
    when(mockRemoteMediaClient.seek(any(MediaSeekOptions.class))).thenReturn(mockPendingResult);
    int[] mediaQueueItemIds = new int[] {1, 2};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 1234);

    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder
        .verify(mockListener)
        .onMediaItemTransition(
            eq(mediaItems.get(0)), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    inOrder.verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
  }

  @Test
  @SuppressWarnings("deprecation") // Verifies deprecated Listener method.
  public void seekTo_sameWindow_notifiesPositionDiscontinuity() {
    startCastSession();
    when(mockRemoteMediaClient.seek(any(MediaSeekOptions.class))).thenReturn(mockPendingResult);
    int[] mediaQueueItemIds = new int[] {1, 2};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
    Timeline timeline = remoteCastPlayer.getCurrentTimeline();
    Object uid = timeline.getWindow(0, new Timeline.Window()).uid;
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 1234);

    Player.PositionInfo oldPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid,
            /* mediaItemIndex= */ 0,
            mediaItems.get(0),
            /* periodUid= */ uid,
            /* periodIndex= */ 0,
            /* positionMs= */ 0,
            /* contentPositionMs= */ 0,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo newPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid,
            /* mediaItemIndex= */ 0,
            mediaItems.get(0),
            /* periodUid= */ uid,
            /* periodIndex= */ 0,
            /* positionMs= */ 1234,
            /* contentPositionMs= */ 1234,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder.verify(mockListener).onPositionDiscontinuity(eq(Player.DISCONTINUITY_REASON_SEEK));
    inOrder
        .verify(mockListener)
        .onPositionDiscontinuity(
            eq(oldPosition), eq(newPosition), eq(Player.DISCONTINUITY_REASON_SEEK));
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(anyInt());
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
  }

  @Test
  public void autoTransition_notifiesMediaItemTransition() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1, 2};
    // When the remote Cast player transitions to an item that wasn't played before, the media state
    // delivers the duration for that media item which updates the timeline accordingly.
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 2);

    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder
        .verify(mockListener)
        .onMediaItemTransition(
            eq(mediaItems.get(0)), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
    inOrder
        .verify(mockListener)
        .onMediaItemTransition(eq(mediaItems.get(1)), eq(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO));
    inOrder.verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
  }

  @Test
  @SuppressWarnings("deprecation") // Mocks deprecated method used by the CastPlayer.
  public void autoTransition_notifiesPositionDiscontinuity() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1, 2};
    int[] streamTypes = {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED};
    long[] durationsFirstMs = {12500, C.TIME_UNSET};
    // When the remote Cast player transitions to an item that wasn't played before, the media state
    // delivers the duration for that media item which updates the timeline accordingly.
    long[] durationsSecondMs = {12500, 22000};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        /* currentItemId= */ 1,
        /* streamTypes= */ streamTypes,
        /* durationsMs= */ durationsFirstMs,
        /* positionMs= */ C.TIME_UNSET,
        /* notifyStatusUpdate= */ true);
    Timeline timeline = remoteCastPlayer.getCurrentTimeline();
    Object oldUid = timeline.getWindow(0, new Timeline.Window()).uid;
    Object newUid = timeline.getWindow(1, new Timeline.Window()).uid;
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        /* currentItemId= */ 2,
        /* streamTypes= */ streamTypes,
        /* durationsMs= */ durationsSecondMs,
        /* positionMs= */ C.TIME_UNSET,
        /* notifyStatusUpdate= */ true);

    Player.PositionInfo oldPosition =
        new Player.PositionInfo(
            /* windowUid= */ oldUid,
            /* mediaItemIndex= */ 0,
            mediaItems.get(0),
            /* periodUid= */ oldUid,
            /* periodIndex= */ 0,
            /* positionMs= */ 12500,
            /* contentPositionMs= */ 12500,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo newPosition =
        new Player.PositionInfo(
            /* windowUid= */ newUid,
            /* mediaItemIndex= */ 1,
            mediaItems.get(1),
            /* periodUid= */ newUid,
            /* periodIndex= */ 1,
            /* positionMs= */ 0,
            /* contentPositionMs= */ 0,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder
        .verify(mockListener)
        .onPositionDiscontinuity(eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    inOrder
        .verify(mockListener)
        .onPositionDiscontinuity(
            eq(oldPosition), eq(newPosition), eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(anyInt());
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
  }

  @Test
  @SuppressWarnings("deprecation") // Verifies deprecated Listener method.
  public void seekBack_notifiesPositionDiscontinuity() {
    startCastSession();
    when(mockRemoteMediaClient.seek(any(MediaSeekOptions.class))).thenReturn(mockPendingResult);
    int[] mediaQueueItemIds = new int[] {1};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    int currentItemId = 1;
    int[] streamTypes = new int[] {MediaInfo.STREAM_TYPE_BUFFERED};
    long[] durationsMs = new long[] {3 * C.DEFAULT_SEEK_BACK_INCREMENT_MS};
    long positionMs = 2 * C.DEFAULT_SEEK_BACK_INCREMENT_MS;

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        currentItemId,
        streamTypes,
        durationsMs,
        positionMs,
        /* notifyStatusUpdate= */ true);
    Timeline timeline = remoteCastPlayer.getCurrentTimeline();
    Object uid = timeline.getWindow(0, new Timeline.Window()).uid;
    remoteCastPlayer.seekBack();

    Player.PositionInfo oldPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid,
            /* mediaItemIndex= */ 0,
            mediaItems.get(0),
            /* periodUid= */ uid,
            /* periodIndex= */ 0,
            /* positionMs= */ 2 * C.DEFAULT_SEEK_BACK_INCREMENT_MS,
            /* contentPositionMs= */ 2 * C.DEFAULT_SEEK_BACK_INCREMENT_MS,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo newPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid,
            /* mediaItemIndex= */ 0,
            mediaItems.get(0),
            /* periodUid= */ uid,
            /* periodIndex= */ 0,
            /* positionMs= */ C.DEFAULT_SEEK_BACK_INCREMENT_MS,
            /* contentPositionMs= */ C.DEFAULT_SEEK_BACK_INCREMENT_MS,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder.verify(mockListener).onPositionDiscontinuity(eq(Player.DISCONTINUITY_REASON_SEEK));
    inOrder
        .verify(mockListener)
        .onPositionDiscontinuity(
            eq(oldPosition), eq(newPosition), eq(Player.DISCONTINUITY_REASON_SEEK));
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(anyInt());
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
  }

  @Test
  @SuppressWarnings("deprecation") // Verifies deprecated Listener method.
  public void seekForward_notifiesPositionDiscontinuity() {
    startCastSession();
    when(mockRemoteMediaClient.seek(any(MediaSeekOptions.class))).thenReturn(mockPendingResult);
    int[] mediaQueueItemIds = new int[] {1};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    int currentItemId = 1;
    int[] streamTypes = new int[] {MediaInfo.STREAM_TYPE_BUFFERED};
    long[] durationsMs = new long[] {2 * C.DEFAULT_SEEK_FORWARD_INCREMENT_MS};
    long positionMs = 0;

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        currentItemId,
        streamTypes,
        durationsMs,
        positionMs,
        /* notifyStatusUpdate= */ true);
    Timeline timeline = remoteCastPlayer.getCurrentTimeline();
    Object uid = timeline.getWindow(0, new Timeline.Window()).uid;
    remoteCastPlayer.seekForward();

    Player.PositionInfo oldPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid,
            /* mediaItemIndex= */ 0,
            mediaItems.get(0),
            /* periodUid= */ uid,
            /* periodIndex= */ 0,
            /* positionMs= */ 0,
            /* contentPositionMs= */ 0,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo newPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid,
            /* mediaItemIndex= */ 0,
            mediaItems.get(0),
            /* periodUid= */ uid,
            /* periodIndex= */ 0,
            /* positionMs= */ C.DEFAULT_SEEK_FORWARD_INCREMENT_MS,
            /* contentPositionMs= */ C.DEFAULT_SEEK_FORWARD_INCREMENT_MS,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    InOrder inOrder = Mockito.inOrder(mockListener);
    inOrder.verify(mockListener).onPositionDiscontinuity(eq(Player.DISCONTINUITY_REASON_SEEK));
    inOrder
        .verify(mockListener)
        .onPositionDiscontinuity(
            eq(oldPosition), eq(newPosition), eq(Player.DISCONTINUITY_REASON_SEEK));
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(anyInt());
    inOrder.verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
  }

  @Test
  @SuppressWarnings("deprecation") // Deprecated volume commands.
  public void isCommandAvailable_isTrueForAvailableCommands() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1, 2};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);

    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_PLAY_PAUSE)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_PREPARE)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_STOP)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SEEK_TO_DEFAULT_POSITION)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)).isFalse();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SEEK_TO_PREVIOUS)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SEEK_TO_NEXT)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SEEK_TO_MEDIA_ITEM)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SEEK_BACK)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SEEK_FORWARD)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SET_SPEED_AND_PITCH)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SET_SHUFFLE_MODE)).isFalse();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SET_REPEAT_MODE)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_GET_CURRENT_MEDIA_ITEM)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_GET_TIMELINE)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_GET_METADATA)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SET_PLAYLIST_METADATA)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_CHANGE_MEDIA_ITEMS)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SET_MEDIA_ITEM)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_GET_AUDIO_ATTRIBUTES)).isFalse();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_GET_VOLUME)).isFalse();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_GET_DEVICE_VOLUME)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SET_VOLUME)).isFalse();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SET_DEVICE_VOLUME)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_ADJUST_DEVICE_VOLUME)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SET_VIDEO_SURFACE)).isFalse();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_GET_TEXT)).isFalse();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_RELEASE)).isTrue();
  }

  @Test
  @SuppressWarnings("deprecation") // Deprecated volume commands.
  public void isCommandAvailable_setVolumeIsSupported() {
    startCastSession();
    when(mockMediaStatus.isMediaCommandSupported(MediaStatus.COMMAND_SET_VOLUME)).thenReturn(true);

    int[] mediaQueueItemIds = new int[] {1, 2};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);

    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_GET_AUDIO_ATTRIBUTES)).isFalse();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_GET_VOLUME)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_GET_DEVICE_VOLUME)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SET_VOLUME)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SET_DEVICE_VOLUME)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_ADJUST_DEVICE_VOLUME)).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS))
        .isTrue();
  }

  @Test
  public void isCommandAvailable_duringUnseekableItem_isFalseForSeekInCurrentCommands() {
    startCastSession();
    MediaItem mediaItem = createMediaItem(/* mediaQueueItemId= */ 1);
    List<MediaItem> mediaItems = ImmutableList.of(mediaItem);
    int[] mediaQueueItemIds = new int[] {1};
    int[] streamTypes = new int[] {MediaInfo.STREAM_TYPE_LIVE};
    long[] durationsMs = new long[] {C.TIME_UNSET};

    remoteCastPlayer.addMediaItem(mediaItem);
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        /* currentItemId= */ 1,
        streamTypes,
        durationsMs,
        /* positionMs= */ C.TIME_UNSET,
        /* notifyStatusUpdate= */ true);

    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)).isFalse();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SEEK_BACK)).isFalse();
    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SEEK_FORWARD)).isFalse();
  }

  @Test
  public void isCommandAvailable_duringUnseekableLiveItem_isFalseForSeekToPrevious() {
    startCastSession();
    MediaItem mediaItem = createMediaItem(/* mediaQueueItemId= */ 1);
    List<MediaItem> mediaItems = ImmutableList.of(mediaItem);
    int[] mediaQueueItemIds = new int[] {1};
    int[] streamTypes = new int[] {MediaInfo.STREAM_TYPE_LIVE};
    long[] durationsMs = new long[] {C.TIME_UNSET};

    remoteCastPlayer.addMediaItem(mediaItem);
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        /* currentItemId= */ 1,
        streamTypes,
        durationsMs,
        /* positionMs= */ C.TIME_UNSET,
        /* notifyStatusUpdate= */ true);

    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SEEK_TO_PREVIOUS)).isFalse();
  }

  @Test
  public void
      isCommandAvailable_duringUnseekableLiveItemWithPreviousWindow_isTrueForSeekToPrevious() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1, 2};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    int[] streamTypes = new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_LIVE};
    long[] durationsMs = new long[] {10_000, C.TIME_UNSET};

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        /* currentItemId= */ 2,
        streamTypes,
        durationsMs,
        /* positionMs= */ C.TIME_UNSET,
        /* notifyStatusUpdate= */ true);

    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SEEK_TO_PREVIOUS)).isTrue();
  }

  @Test
  public void isCommandAvailable_duringLiveItem_isTrueForSeekToNext() {
    startCastSession();
    MediaItem mediaItem = createMediaItem(/* mediaQueueItemId= */ 1);
    List<MediaItem> mediaItems = ImmutableList.of(mediaItem);
    int[] mediaQueueItemIds = new int[] {1};
    int[] streamTypes = new int[] {MediaInfo.STREAM_TYPE_LIVE};
    long[] durationsMs = new long[] {C.TIME_UNSET};

    remoteCastPlayer.addMediaItem(mediaItem);
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        /* currentItemId= */ 1,
        streamTypes,
        durationsMs,
        /* positionMs= */ C.TIME_UNSET,
        /* notifyStatusUpdate= */ true);

    assertThat(remoteCastPlayer.isCommandAvailable(COMMAND_SEEK_TO_NEXT)).isTrue();
  }

  @Test
  public void seekTo_nextWindow_notifiesAvailableCommandsChanged() {
    startCastSession();
    when(mockRemoteMediaClient.queueJumpToItem(anyInt(), anyLong(), eq(null)))
        .thenReturn(mockPendingResult);
    Player.Commands commandsWithSeekToPreviousWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM);
    Player.Commands commandsWithSeekToNextWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT);
    Player.Commands commandsWithSeekToPreviousAndNextWindow =
        createWithDefaultCommands(
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT);
    int[] mediaQueueItemIds = new int[] {1, 2, 3, 4};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToNextWindow);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 0);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToPreviousAndNextWindow);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 2, /* positionMs= */ 0);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 3, /* positionMs= */ 0);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToPreviousWindow);
    verify(mockListener, times(3)).onAvailableCommandsChanged(any());
  }

  @Test
  public void seekTo_previousWindow_notifiesAvailableCommandsChanged() {
    startCastSession();
    when(mockRemoteMediaClient.queueJumpToItem(anyInt(), anyLong(), eq(null)))
        .thenReturn(mockPendingResult);
    Player.Commands commandsWithSeekToPreviousWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM);
    Player.Commands commandsWithSeekToNextWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT);
    Player.Commands commandsWithSeekToPreviousAndNextWindow =
        createWithDefaultCommands(
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT);
    int[] mediaQueueItemIds = new int[] {1, 2, 3, 4};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 4);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToPreviousWindow);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 2, /* positionMs= */ 0);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToPreviousAndNextWindow);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 0);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 0);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToNextWindow);
    verify(mockListener, times(3)).onAvailableCommandsChanged(any());
  }

  @Test
  public void seekTo_sameWindow_doesNotNotifyAvailableCommandsChanged() {
    startCastSession();
    when(mockRemoteMediaClient.seek(any(MediaSeekOptions.class))).thenReturn(mockPendingResult);
    Player.Commands defaultCommands = createWithDefaultCommands();
    int[] mediaQueueItemIds = new int[] {1};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);

    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 200);
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 100);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());
  }

  @Test
  public void addMediaItem_atTheEnd_notifiesAvailableCommandsChanged() {
    startCastSession();
    Player.Commands defaultCommands = createWithDefaultCommands();
    Player.Commands commandsWithSeekToNextWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT);
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem mediaItem3 = createMediaItem(/* mediaQueueItemId= */ 3);

    remoteCastPlayer.addMediaItem(mediaItem1);
    updateTimeLine(
        ImmutableList.of(mediaItem1),
        /* mediaQueueItemIds= */ new int[] {1},
        /* currentItemId= */ 1);
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    remoteCastPlayer.addMediaItem(mediaItem2);
    updateTimeLine(
        ImmutableList.of(mediaItem1, mediaItem2),
        /* mediaQueueItemIds= */ new int[] {1, 2},
        /* currentItemId= */ 1);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToNextWindow);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    remoteCastPlayer.addMediaItem(mediaItem3);
    updateTimeLine(
        ImmutableList.of(mediaItem1, mediaItem2, mediaItem3),
        /* mediaQueueItemIds= */ new int[] {1, 2, 3},
        /* currentItemId= */ 1);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());
  }

  @Test
  public void addMediaItem_atTheStart_notifiesAvailableCommandsChanged() {
    startCastSession();
    Player.Commands defaultCommands = createWithDefaultCommands();
    Player.Commands commandsWithSeekToPreviousWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM);
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem mediaItem3 = createMediaItem(/* mediaQueueItemId= */ 3);

    remoteCastPlayer.addMediaItem(mediaItem1);
    updateTimeLine(
        ImmutableList.of(mediaItem1),
        /* mediaQueueItemIds= */ new int[] {1},
        /* currentItemId= */ 1);
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    remoteCastPlayer.addMediaItem(/* index= */ 0, mediaItem2);
    updateTimeLine(
        ImmutableList.of(mediaItem2, mediaItem1),
        /* mediaQueueItemIds= */ new int[] {2, 1},
        /* currentItemId= */ 1);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToPreviousWindow);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    remoteCastPlayer.addMediaItem(/* index= */ 0, mediaItem3);
    updateTimeLine(
        ImmutableList.of(mediaItem3, mediaItem2, mediaItem1),
        /* mediaQueueItemIds= */ new int[] {3, 2, 1},
        /* currentItemId= */ 1);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());
  }

  @Test
  public void removeMediaItem_atTheEnd_notifiesAvailableCommandsChanged() {
    startCastSession();
    Player.Commands defaultCommands = createWithDefaultCommands();
    Player.Commands commandsWithSeekToNextWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT);
    Player.Commands emptyTimelineCommands = createWithDefaultCommands(/* isTimelineEmpty= */ true);
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem mediaItem3 = createMediaItem(/* mediaQueueItemId= */ 3);

    remoteCastPlayer.addMediaItems(ImmutableList.of(mediaItem1, mediaItem2, mediaItem3));
    updateTimeLine(
        ImmutableList.of(mediaItem1, mediaItem2, mediaItem3),
        /* mediaQueueItemIds= */ new int[] {1, 2, 3},
        /* currentItemId= */ 1);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToNextWindow);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    remoteCastPlayer.removeMediaItem(/* index= */ 2);
    updateTimeLine(
        ImmutableList.of(mediaItem1, mediaItem2),
        /* mediaQueueItemIds= */ new int[] {1, 2},
        /* currentItemId= */ 1);
    verify(mockListener).onAvailableCommandsChanged(any());

    remoteCastPlayer.removeMediaItem(/* index= */ 1);
    updateTimeLine(
        ImmutableList.of(mediaItem1),
        /* mediaQueueItemIds= */ new int[] {1},
        /* currentItemId= */ 1);
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    remoteCastPlayer.removeMediaItem(/* index= */ 0);
    updateTimeLine(
        ImmutableList.of(),
        /* mediaQueueItemIds= */ new int[0],
        /* currentItemId= */ C.INDEX_UNSET);
    verify(mockListener).onAvailableCommandsChanged(emptyTimelineCommands);
    verify(mockListener, times(3)).onAvailableCommandsChanged(any());
  }

  @Test
  public void removeMediaItem_atTheStart_notifiesAvailableCommandsChanged() {
    startCastSession();
    Player.Commands defaultCommands = createWithDefaultCommands();
    Player.Commands commandsWithSeekToPreviousWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM);
    Player.Commands emptyTimelineCommands = createWithDefaultCommands(/* isTimelineEmpty= */ true);
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem mediaItem3 = createMediaItem(/* mediaQueueItemId= */ 3);

    remoteCastPlayer.addMediaItems(ImmutableList.of(mediaItem1, mediaItem2, mediaItem3));
    updateTimeLine(
        ImmutableList.of(mediaItem1, mediaItem2, mediaItem3),
        /* mediaQueueItemIds= */ new int[] {1, 2, 3},
        /* currentItemId= */ 3);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToPreviousWindow);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    remoteCastPlayer.removeMediaItem(/* index= */ 0);
    updateTimeLine(
        ImmutableList.of(mediaItem2, mediaItem3),
        /* mediaQueueItemIds= */ new int[] {2, 3},
        /* currentItemId= */ 3);
    verify(mockListener).onAvailableCommandsChanged(any());

    remoteCastPlayer.removeMediaItem(/* index= */ 0);
    updateTimeLine(
        ImmutableList.of(mediaItem3),
        /* mediaQueueItemIds= */ new int[] {3},
        /* currentItemId= */ 3);
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());

    remoteCastPlayer.removeMediaItem(/* index= */ 0);
    updateTimeLine(
        ImmutableList.of(),
        /* mediaQueueItemIds= */ new int[0],
        /* currentItemId= */ C.INDEX_UNSET);
    verify(mockListener).onAvailableCommandsChanged(emptyTimelineCommands);
    verify(mockListener, times(3)).onAvailableCommandsChanged(any());
  }

  @Test
  public void removeMediaItem_current_notifiesAvailableCommandsChanged() {
    startCastSession();
    Player.Commands defaultCommands = createWithDefaultCommands();
    Player.Commands commandsWithSeekToNextWindow =
        createWithDefaultCommands(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT);
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);

    remoteCastPlayer.addMediaItems(ImmutableList.of(mediaItem1, mediaItem2));
    updateTimeLine(
        ImmutableList.of(mediaItem1, mediaItem2),
        /* mediaQueueItemIds= */ new int[] {1, 2},
        /* currentItemId= */ 1);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToNextWindow);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    remoteCastPlayer.removeMediaItem(/* index= */ 0);
    updateTimeLine(
        ImmutableList.of(mediaItem2),
        /* mediaQueueItemIds= */ new int[] {2},
        /* currentItemId= */ 2);
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());
  }

  @Test
  public void setRepeatMode_all_notifiesAvailableCommandsChanged() {
    startCastSession();
    when(mockRemoteMediaClient.queueSetRepeatMode(anyInt(), eq(null)))
        .thenReturn(mockPendingResult);
    Player.Commands defaultCommands = createWithDefaultCommands();
    Player.Commands commandsWithSeekToPreviousAndNextWindow =
        createWithDefaultCommands(
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT);
    int[] mediaQueueItemIds = new int[] {1};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ALL);
    verify(mockListener).onAvailableCommandsChanged(commandsWithSeekToPreviousAndNextWindow);
    verify(mockListener, times(2)).onAvailableCommandsChanged(any());
  }

  @Test
  public void setRepeatMode_one_doesNotNotifyAvailableCommandsChanged() {
    startCastSession();
    when(mockRemoteMediaClient.queueSetRepeatMode(anyInt(), eq(null)))
        .thenReturn(mockPendingResult);
    Player.Commands defaultCommands = createWithDefaultCommands();
    int[] mediaQueueItemIds = new int[] {1};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);

    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
    verify(mockListener).onAvailableCommandsChanged(defaultCommands);
    // Check that there were no other calls to onAvailableCommandsChanged.
    verify(mockListener).onAvailableCommandsChanged(any());

    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ONE);
    verify(mockListener).onAvailableCommandsChanged(any());
  }

  @Test
  public void setMediaItems_doesNotifyOnMediaMetadataChanged() {
    startCastSession();
    when(mockRemoteMediaClient.queueJumpToItem(anyInt(), anyLong(), eq(null)))
        .thenReturn(mockPendingResult);
    ArgumentCaptor<MediaMetadata> metadataCaptor = ArgumentCaptor.forClass(MediaMetadata.class);
    String uri1 = "http://www.google.com/video1";
    String uri2 = "http://www.google.com/video2";
    ImmutableList<MediaItem> firstPlaylist =
        ImmutableList.of(
            new MediaItem.Builder()
                .setUri(uri1)
                .setMimeType(MimeTypes.APPLICATION_MPD)
                .setMediaMetadata(new MediaMetadata.Builder().setArtist("foo").build())
                .build());
    ImmutableList<MediaItem> secondPlaylist =
        ImmutableList.of(
            new MediaItem.Builder()
                .setUri(Uri.EMPTY)
                .setMediaMetadata(new MediaMetadata.Builder().setArtist("bar").build())
                .setMimeType(MimeTypes.APPLICATION_MPD)
                .build(),
            new MediaItem.Builder()
                .setUri(uri2)
                .setMimeType(MimeTypes.APPLICATION_MP4)
                .setMediaMetadata(new MediaMetadata.Builder().setArtist("foobar").build())
                .build());
    remoteCastPlayer.addListener(mockListener);

    MediaMetadata initialMetadata = remoteCastPlayer.getMediaMetadata();
    remoteCastPlayer.setMediaItems(
        firstPlaylist, /* startIndex= */ 0, /* startPositionMs= */ 2000L);
    updateTimeLine(firstPlaylist, /* mediaQueueItemIds= */ new int[] {1}, /* currentItemId= */ 1);
    MediaMetadata firstMetadata = remoteCastPlayer.getMediaMetadata();
    // Replacing existing playlist.
    remoteCastPlayer.setMediaItems(secondPlaylist, /* startIndex= */ 1, /* startPositionMs= */ 0L);
    updateTimeLine(
        secondPlaylist, /* mediaQueueItemIds= */ new int[] {2, 3}, /* currentItemId= */ 3);
    MediaMetadata secondMetadata = remoteCastPlayer.getMediaMetadata();
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 0);
    MediaMetadata thirdMetadata = remoteCastPlayer.getMediaMetadata();

    verify(mockListener, times(3)).onMediaItemTransition(mediaItemCaptor.capture(), anyInt());
    assertThat(mediaItemCaptor.getAllValues())
        .containsExactly(firstPlaylist.get(0), secondPlaylist.get(1), secondPlaylist.get(0))
        .inOrder();
    verify(mockListener, times(3)).onMediaMetadataChanged(metadataCaptor.capture());
    assertThat(metadataCaptor.getAllValues())
        .containsExactly(
            firstPlaylist.get(0).mediaMetadata,
            secondPlaylist.get(1).mediaMetadata,
            secondPlaylist.get(0).mediaMetadata)
        .inOrder();
    assertThat(initialMetadata).isEqualTo(MediaMetadata.EMPTY);
    assertThat(ImmutableList.of(firstMetadata, secondMetadata, thirdMetadata))
        .containsExactly(
            firstPlaylist.get(0).mediaMetadata,
            secondPlaylist.get(1).mediaMetadata,
            secondPlaylist.get(0).mediaMetadata)
        .inOrder();
  }

  @Test
  public void setMediaItems_equalMetadata_doesNotNotifyOnMediaMetadataChanged() {
    startCastSession();
    when(mockRemoteMediaClient.queueJumpToItem(anyInt(), anyLong(), eq(null)))
        .thenReturn(mockPendingResult);
    String uri1 = "http://www.google.com/video1";
    String uri2 = "http://www.google.com/video2";
    ImmutableList<MediaItem> firstPlaylist =
        ImmutableList.of(
            new MediaItem.Builder()
                .setUri(uri1)
                .setMimeType(MimeTypes.APPLICATION_MPD)
                .setTag(1)
                .build());
    ImmutableList<MediaItem> secondPlaylist =
        ImmutableList.of(
            new MediaItem.Builder()
                .setMediaMetadata(MediaMetadata.EMPTY)
                .setUri(Uri.EMPTY)
                .setTag(2)
                .setMimeType(MimeTypes.APPLICATION_MPD)
                .build(),
            new MediaItem.Builder()
                .setUri(uri2)
                .setMimeType(MimeTypes.APPLICATION_MP4)
                .setTag(3)
                .build());
    remoteCastPlayer.addListener(mockListener);

    remoteCastPlayer.setMediaItems(
        firstPlaylist, /* startIndex= */ 0, /* startPositionMs= */ 2000L);
    updateTimeLine(firstPlaylist, /* mediaQueueItemIds= */ new int[] {1}, /* currentItemId= */ 1);
    remoteCastPlayer.setMediaItems(secondPlaylist, /* startIndex= */ 1, /* startPositionMs= */ 0L);
    updateTimeLine(
        secondPlaylist, /* mediaQueueItemIds= */ new int[] {2, 3}, /* currentItemId= */ 3);
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 0);

    verify(mockListener, times(3)).onMediaItemTransition(any(), anyInt());
    verify(mockListener, never()).onMediaMetadataChanged(any());
  }

  @Test
  public void setPlaylistMetadata_doesNotifyOnPlaylistMetadataChanged() {
    startCastSession();
    remoteCastPlayer.addListener(mockListener);

    MediaMetadata metadata = new MediaMetadata.Builder().setArtist("foo").build();

    assertThat(remoteCastPlayer.getPlaylistMetadata()).isEqualTo(MediaMetadata.EMPTY);

    remoteCastPlayer.setPlaylistMetadata(metadata);

    assertThat(remoteCastPlayer.getPlaylistMetadata()).isEqualTo(metadata);

    verify(mockListener).onPlaylistMetadataChanged(metadata);
  }

  @Test
  public void setPlaylistMetadata_equalMetadata_doesNotNotifyOnPlaylistMetadataChanged() {
    startCastSession();
    remoteCastPlayer.addListener(mockListener);

    MediaMetadata metadata = new MediaMetadata.Builder().setArtist("foo").build();

    remoteCastPlayer.setPlaylistMetadata(metadata);
    remoteCastPlayer.setPlaylistMetadata(metadata);

    assertThat(remoteCastPlayer.getPlaylistMetadata()).isEqualTo(metadata);

    verify(mockListener).onPlaylistMetadataChanged(metadata);
  }

  @Test
  public void getDeviceInfo_returnsCorrectDeviceInfoWithPlaybackTypeRemote() {
    startCastSession();
    DeviceInfo deviceInfo = remoteCastPlayer.getDeviceInfo();

    assertThat(deviceInfo).isEqualTo(CastPlayer.DEVICE_INFO_REMOTE_EMPTY);
    assertThat(deviceInfo.playbackType).isEqualTo(DeviceInfo.PLAYBACK_TYPE_REMOTE);
  }

  @Test
  public void setDeviceVolume_updatesCastSessionVolume() throws IOException {
    startCastSession();
    int maxVolume = remoteCastPlayer.getDeviceInfo().maxVolume;
    int volumeToSet = 10;
    remoteCastPlayer.addListener(mockListener);
    remoteCastPlayer.setDeviceVolume(volumeToSet, /* flags= */ 0);

    verify(mockListener).onDeviceVolumeChanged(volumeToSet, /* muted= */ false);
    verify(mockCastSession).setVolume((double) volumeToSet / maxVolume);
    assertThat(remoteCastPlayer.getDeviceVolume()).isEqualTo(volumeToSet);

    double newCastSessionVolume = .25;
    int expectedDeviceVolume = (int) (newCastSessionVolume * maxVolume);
    when(mockCastSession.getVolume()).thenReturn(newCastSessionVolume);
    castListener.onVolumeChanged();
    assertThat(remoteCastPlayer.getDeviceVolume()).isEqualTo(expectedDeviceVolume);
    verify(mockListener).onDeviceVolumeChanged(volumeToSet, /* muted= */ false);
  }

  @Test
  public void setDeviceMuted_mutesCastSession() throws IOException {
    startCastSession();
    remoteCastPlayer.addListener(mockListener);
    remoteCastPlayer.setDeviceMuted(true, /* flags= */ 0);

    verify(mockListener).onDeviceVolumeChanged(0, /* muted= */ true);
    verify(mockCastSession).setMute(true);
    assertThat(remoteCastPlayer.isDeviceMuted()).isTrue();

    when(mockCastSession.isMute()).thenReturn(false);
    castListener.onVolumeChanged();
    assertThat(remoteCastPlayer.isDeviceMuted()).isFalse();
    verify(mockListener).onDeviceVolumeChanged(0, /* muted= */ false);
  }

  @Test
  public void onStatusUpdated_withMediaTracks_invokesTrackSelector() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    MediaTrack audioTrack = new MediaTrack.Builder(1, MediaTrack.TYPE_AUDIO).build();
    List<MediaTrack> mediaTracks = Collections.singletonList(audioTrack);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaStatus.getActiveTrackIds()).thenReturn(new long[] {1});

    remoteMediaClientCallback.onStatusUpdated();

    verify(spyTrackSelector).evaluate(any());
  }

  @Test
  public void invalidateTracks_invokesTrackSelector() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    MediaTrack audioTrack = new MediaTrack.Builder(1, MediaTrack.TYPE_AUDIO).build();
    List<MediaTrack> mediaTracks = Collections.singletonList(audioTrack);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaStatus.getActiveTrackIds()).thenReturn(new long[] {1});
    remoteMediaClientCallback.onStatusUpdated();
    verify(spyTrackSelector).evaluate(any());

    spyTrackSelector.invalidate();

    verify(spyTrackSelector, times(2)).evaluate(any());
  }

  @Test
  public void onStatusUpdated_withPendingTrackSelection_doesNotInvokeTrackSelector() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    doAnswer(invocation -> {
          CastTrackSelectorRequest request = invocation.getArgument(0);
          return new CastTrackSelectorResult(
              ImmutableSet.of(request.trackGroupList.get(1)), request.trackSelectionParameters);
        })
        .when(spyTrackSelector)
        .evaluate(any());
    when(mockRemoteMediaClient.setActiveMediaTracks(any())).thenReturn(mockPendingResult);
    MediaTrack audioTrack = new MediaTrack.Builder(1, MediaTrack.TYPE_AUDIO).build();
    MediaTrack videoTrack = new MediaTrack.Builder(2, MediaTrack.TYPE_VIDEO).build();
    List<MediaTrack> mediaTracks = Arrays.asList(audioTrack, videoTrack);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaStatus.getActiveTrackIds()).thenReturn(new long[] {1});
    remoteMediaClientCallback.onStatusUpdated();
    verify(spyTrackSelector).evaluate(any());
    clearInvocations(spyTrackSelector);
    verify(mockRemoteMediaClient).setActiveMediaTracks(new long[] {2});
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());

    // Another status update arrives before the result callback.
    remoteMediaClientCallback.onStatusUpdated();
    verify(spyTrackSelector, never()).evaluate(any());
    // Now the result callback is called.
    ResultCallback<RemoteMediaClient.MediaChannelResult> callback =
        setResultCallbackArgumentCaptor.getValue();
    when(mockMediaStatus.getActiveTrackIds()).thenReturn(new long[] {2});
    callback.onResult(mock(RemoteMediaClient.MediaChannelResult.class));

    verify(spyTrackSelector).evaluate(any());
  }

  @Test
  public void onStatusUpdated_afterMaskingCompletes_acceptsSubsequentUpdates() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    doAnswer(invocation -> {
          CastTrackSelectorRequest request = invocation.getArgument(0);
          return new CastTrackSelectorResult(
              ImmutableSet.of(request.trackGroupList.get(1)), request.trackSelectionParameters);
        })
        .when(spyTrackSelector)
        .evaluate(any());
    when(mockRemoteMediaClient.setActiveMediaTracks(any())).thenReturn(mockPendingResult);
    MediaTrack audioTrack = new MediaTrack.Builder(1, MediaTrack.TYPE_AUDIO).build();
    MediaTrack videoTrack = new MediaTrack.Builder(2, MediaTrack.TYPE_VIDEO).build();
    List<MediaTrack> mediaTracks = Arrays.asList(audioTrack, videoTrack);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaStatus.getActiveTrackIds()).thenReturn(new long[] {1});
    // Trigger initial evaluation and capture the callback to start in a masking state.
    remoteMediaClientCallback.onStatusUpdated();
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());

    // Complete the masking command.
    ResultCallback<RemoteMediaClient.MediaChannelResult> callback =
        setResultCallbackArgumentCaptor.getValue();
    when(mockMediaStatus.getActiveTrackIds()).thenReturn(new long[] {2});
    callback.onResult(mock(RemoteMediaClient.MediaChannelResult.class));
    // Clear all prior evaluations to focus only on the subsequent update.
    clearInvocations(spyTrackSelector);
    // A subsequent status update arrives after the result callback, with a different track active.
    when(mockMediaStatus.getActiveTrackIds()).thenReturn(new long[] {1});
    remoteMediaClientCallback.onStatusUpdated();

    // Verify that this subsequent update is NOT ignored and evaluates with the correct parameters.
    TrackGroup group1 = CastUtils.mediaTrackToTrackGroup(0, audioTrack);
    TrackGroup group2 = CastUtils.mediaTrackToTrackGroup(0, videoTrack);
    CastTrackSelectorRequest expectedRequest =
        new CastTrackSelectorRequest(
            /* mediaItemId= */ 0,
            TrackSelectionParameters.DEFAULT,
            ImmutableList.of(group1, group2),
            ImmutableList.of(audioTrack, videoTrack),
            ImmutableSet.of(group1),
            TRACK_SELECTION_REQUEST_REASON_RECEIVER_UPDATE);
    verify(spyTrackSelector).evaluate(expectedRequest);
  }

  @Test
  public void onSessionChange_clearsMaskingState_acceptsSubsequentUpdates() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    doAnswer(invocation -> {
          CastTrackSelectorRequest request = invocation.getArgument(0);
          return new CastTrackSelectorResult(
              ImmutableSet.of(request.trackGroupList.get(1)), request.trackSelectionParameters);
        })
        .when(spyTrackSelector)
        .evaluate(any());
    when(mockRemoteMediaClient.setActiveMediaTracks(any())).thenReturn(mockPendingResult);
    MediaTrack audioTrack = new MediaTrack.Builder(1, MediaTrack.TYPE_AUDIO).build();
    MediaTrack videoTrack = new MediaTrack.Builder(2, MediaTrack.TYPE_VIDEO).build();
    List<MediaTrack> mediaTracks = Arrays.asList(audioTrack, videoTrack);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaStatus.getActiveTrackIds()).thenReturn(new long[] {1});
    // Trigger initial evaluation and capture the callback to start in a masking state.
    remoteMediaClientCallback.onStatusUpdated();
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());

    // Disconnect the session abruptly (simulates network drop - callback never fires).
    endCastSession(0);
    shadowOf(Looper.getMainLooper()).idle(); // Flush disconnection events
    // Mock the TV to already have the selector's preferred track active (ID 2) upon reconnect.
    // This prevents the player from sending a new command and setting a new masking lock during
    // sync.
    currentMediaStatus = mockMediaStatus;
    when(mockMediaStatus.getActiveTrackIds()).thenReturn(new long[] {2});
    // Reconnect to a new session.
    startCastSession();
    shadowOf(Looper.getMainLooper()).idle(); // Flush reconnection events
    // Clear all prior evaluations to focus only on the post-reconnect update.
    clearInvocations(spyTrackSelector);
    // TV sends a status update in the new session, reporting a different active track (ID 1).
    when(mockMediaStatus.getActiveTrackIds()).thenReturn(new long[] {1});
    remoteMediaClientCallback.onStatusUpdated();

    // Verify that this subsequent update is NOT ignored (proving the old masking lock was cleared)
    // and evaluates with the correct parameters.
    TrackGroup group1 = CastUtils.mediaTrackToTrackGroup(0, audioTrack);
    TrackGroup group2 = CastUtils.mediaTrackToTrackGroup(0, videoTrack);
    CastTrackSelectorRequest expectedRequest =
        new CastTrackSelectorRequest(
            /* mediaItemId= */ 0,
            TrackSelectionParameters.DEFAULT,
            ImmutableList.of(group1, group2),
            ImmutableList.of(audioTrack, videoTrack),
            ImmutableSet.of(group1),
            TRACK_SELECTION_REQUEST_REASON_RECEIVER_UPDATE);
    verify(spyTrackSelector).evaluate(expectedRequest);
  }

  @Test
  public void onStatusUpdated_trackSelectorReturnsSameTracksAndParams_doesNothing() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    MediaTrack audioTrack = new MediaTrack.Builder(1, MediaTrack.TYPE_AUDIO).build();
    List<MediaTrack> mediaTracks = Collections.singletonList(audioTrack);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaStatus.getActiveTrackIds()).thenReturn(new long[] {1});
    // The selector returns the same active tracks and parameters.
    doAnswer(invocation -> {
          CastTrackSelectorRequest request = invocation.getArgument(0);
          return new CastTrackSelectorResult(
              request.currentlySelectedTrackGroups, request.trackSelectionParameters);
        })
        .when(spyTrackSelector)
        .evaluate(any());

    remoteMediaClientCallback.onStatusUpdated();

    verify(spyTrackSelector).evaluate(any());
    verify(mockRemoteMediaClient, never()).setActiveMediaTracks(any());
    verify(mockListener, never()).onTrackSelectionParametersChanged(any());
  }

  @Test
  public void onStatusUpdated_trackSelectorChangesTrackSelection_callsSetActiveMediaTracks() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    List<MediaTrack> mediaTracks = Arrays.asList(FAKE_MEDIA_TRACK_AUDIO, FAKE_MEDIA_TRACK_VIDEO);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaStatus.getActiveTrackIds())
        .thenReturn(new long[] {FAKE_MEDIA_TRACK_AUDIO.getId()});
    when(mockRemoteMediaClient.setActiveMediaTracks(any())).thenReturn(mockPendingResult);

    doAnswer(invocation -> {
          CastTrackSelectorRequest request = invocation.getArgument(0);
          ImmutableSet<TrackGroup> videoTrackSet =
              request.trackGroupList.stream()
                  .filter(it -> it.type == C.TRACK_TYPE_VIDEO)
                  .collect(toImmutableSet());
          return new CastTrackSelectorResult(videoTrackSet, TrackSelectionParameters.DEFAULT);
        })
        .when(spyTrackSelector)
        .evaluate(any());
    remoteMediaClientCallback.onStatusUpdated();

    verify(spyTrackSelector).evaluate(trackSelectionArgumentCaptor.capture());
    assertThat(trackSelectionArgumentCaptor.getValue().trackSelectionRequestReason)
        .isEqualTo(TRACK_SELECTION_REQUEST_REASON_RECEIVER_UPDATE);
    verify(mockRemoteMediaClient).setActiveMediaTracks(new long[] {FAKE_MEDIA_TRACK_VIDEO.getId()});
    verify(mockListener, never()).onTrackSelectionParametersChanged(any());
    verify(mockListener).onTracksChanged(any());
  }

  @Test
  public void isCommandAvailable_withTrackSelector_returnsTrueForTrackSelectionCommand() {
    RemoteCastPlayer remoteCastPlayerWithTrackSelector =
        new RemoteCastPlayer.Builder(ApplicationProvider.getApplicationContext())
            .setMediaItemConverter(mediaItemConverter)
            .setTrackSelector(
                new CastTrackSelector() {
                  @Override
                  public CastTrackSelectorResult evaluate(CastTrackSelectorRequest request) {
                    return request.buildResultUpon().build();
                  }
                })
            .build();

    assertThat(
            remoteCastPlayerWithTrackSelector
                .getAvailableCommands()
                .contains(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS))
        .isTrue();

    remoteCastPlayerWithTrackSelector.release();
  }

  @Test
  public void isCommandAvailable_withoutTrackSelector_returnsFalseForTrackSelectionCommand() {
    startCastSession();
    RemoteCastPlayer remoteCastPlayerWithoutTrackSelector =
        new RemoteCastPlayer.Builder(ApplicationProvider.getApplicationContext())
            .setMediaItemConverter(mediaItemConverter)
            .build();
    Listener mockListener = mock(Listener.class);
    remoteCastPlayerWithoutTrackSelector.addListener(mockListener);
    TrackSelectionParameters currentParams =
        remoteCastPlayerWithoutTrackSelector.getTrackSelectionParameters();

    boolean isTrackSelectionSupported =
        remoteCastPlayerWithoutTrackSelector.isCommandAvailable(
            Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS);
    remoteCastPlayerWithoutTrackSelector.setTrackSelectionParameters(
        currentParams.buildUpon().setPreferredAudioLanguage("ja").build());
    shadowOf(Looper.getMainLooper()).idle();
    remoteMediaClientCallback.onStatusUpdated();

    assertThat(isTrackSelectionSupported).isFalse();
    verify(mockListener, never()).onTrackSelectionParametersChanged(any());
    verify(mockRemoteMediaClient, never()).setActiveMediaTracks(any());

    remoteCastPlayerWithoutTrackSelector.release();
  }

  @Test
  public void onStatusUpdated_withNonChangingSelectionRequest_doesNotCallTrackSelector() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    List<MediaTrack> mediaTracks = Collections.singletonList(FAKE_MEDIA_TRACK_AUDIO);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    remoteCastPlayer.setTrackSelectionParameters(
        new TrackSelectionParameters.Builder().setPreferredAudioLanguage("ja").build());
    shadowOf(Looper.getMainLooper()).idle();
    clearInvocations(spyTrackSelector);

    remoteMediaClientCallback.onStatusUpdated();
    remoteMediaClientCallback.onStatusUpdated();

    // Should be called only once. In the second update, nothing has changed.
    verify(spyTrackSelector).evaluate(any());
  }

  @Test
  public void castTrackSelectorInvalidate_withNonChangingSelectionRequest_callsTrackSelector() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    List<MediaTrack> mediaTracks = Collections.singletonList(FAKE_MEDIA_TRACK_AUDIO);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    remoteCastPlayer.setTrackSelectionParameters(
        new TrackSelectionParameters.Builder().setPreferredAudioLanguage("ja").build());
    shadowOf(Looper.getMainLooper()).idle();
    clearInvocations(spyTrackSelector);

    spyTrackSelector.invalidate();
    spyTrackSelector.invalidate();

    // Should be called only once. In the second update, nothing has changed.
    verify(spyTrackSelector, times(2)).evaluate(any());
  }

  @Test
  public void setTrackSelectorParameters_whileMaskingSelection_callsTrackSelector() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    List<MediaTrack> mediaTracks = Collections.singletonList(FAKE_MEDIA_TRACK_AUDIO);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaStatus.getActiveTrackIds())
        .thenReturn(new long[] {FAKE_MEDIA_TRACK_AUDIO.getId()});
    shadowOf(Looper.getMainLooper()).idle();
    doAnswer(invocation -> {
          CastTrackSelectorRequest request = invocation.getArgument(0);
          return request.buildResultUpon().setSelections(ImmutableSet.of()).build();
        })
        .when(spyTrackSelector)
        .evaluate(any());
    when(mockRemoteMediaClient.setActiveMediaTracks(any())).thenReturn(mockPendingResult);
    remoteMediaClientCallback.onStatusUpdated();
    clearInvocations(spyTrackSelector);

    remoteCastPlayer.setTrackSelectionParameters(
        new TrackSelectionParameters.Builder().setPreferredAudioLanguage("ja").build());

    verify(spyTrackSelector).evaluate(any());
  }

  @Test
  public void onStatusUpdated_whileMasking_doesNotCallTrackSelector() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    List<MediaTrack> mediaTracks = Collections.singletonList(FAKE_MEDIA_TRACK_AUDIO);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaStatus.getActiveTrackIds())
        .thenReturn(new long[] {FAKE_MEDIA_TRACK_AUDIO.getId()});
    shadowOf(Looper.getMainLooper()).idle();
    doAnswer(invocation -> {
          CastTrackSelectorRequest request = invocation.getArgument(0);
          return request.buildResultUpon().setSelections(ImmutableSet.of()).build();
        })
        .when(spyTrackSelector)
        .evaluate(any());
    when(mockRemoteMediaClient.setActiveMediaTracks(any())).thenReturn(mockPendingResult);
    spyTrackSelector.invalidate();
    clearInvocations(spyTrackSelector);

    remoteMediaClientCallback.onStatusUpdated();

    verify(spyTrackSelector, never()).evaluate(any());
  }

  @Test
  public void onStatusUpdated_trackSelectorReturnsInvalidTrack_throwsException() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    List<MediaTrack> mediaTracks = Arrays.asList(FAKE_MEDIA_TRACK_AUDIO, FAKE_MEDIA_TRACK_VIDEO);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaStatus.getActiveTrackIds())
        .thenReturn(new long[] {FAKE_MEDIA_TRACK_AUDIO.getId()});
    TrackGroup invalidTrackGroup = new TrackGroup(new Format.Builder().build());
    doAnswer(invocation -> {
          CastTrackSelectorRequest request = invocation.getArgument(0);
          return new CastTrackSelectorResult(
              ImmutableSet.of(invalidTrackGroup), request.trackSelectionParameters);
        })
        .when(spyTrackSelector)
        .evaluate(any());

    assertThrows(IllegalStateException.class, () -> remoteMediaClientCallback.onStatusUpdated());
  }

  @Test
  public void invalidateTrackSelection_withNewParameters_invokesExpectedListeners() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    List<MediaTrack> mediaTracks = Collections.singletonList(FAKE_MEDIA_TRACK_AUDIO);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaStatus.getActiveTrackIds())
        .thenReturn(new long[] {FAKE_MEDIA_TRACK_AUDIO.getId()});
    remoteMediaClientCallback.onStatusUpdated();
    reset(mockListener);
    reset(spyTrackSelector);
    TrackSelectionParameters newParameters =
        new TrackSelectionParameters.Builder().setMaxVideoBitrate(123).build();
    doAnswer(invocation -> {
          CastTrackSelectorRequest request = invocation.getArgument(0);
          return request.buildResultUpon().setTrackSelectionParameters(newParameters).build();
        })
        .when(spyTrackSelector)
        .evaluate(any());

    spyTrackSelector.invalidate();

    assertThat(remoteCastPlayer.getTrackSelectionParameters()).isEqualTo(newParameters);
    verify(spyTrackSelector).evaluate(trackSelectionArgumentCaptor.capture());
    int reason = trackSelectionArgumentCaptor.getValue().trackSelectionRequestReason;
    assertThat(reason).isEqualTo(TRACK_SELECTION_REQUEST_REASON_INVALIDATION);
    verify(mockRemoteMediaClient, never()).setActiveMediaTracks(any());
    verify(mockListener).onTrackSelectionParametersChanged(newParameters);
    verify(mockListener, never()).onTracksChanged(any());
  }

  @Test
  public void setTrackSelectionParameters_triggersTrackSelectionAndMasksTracks() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    List<MediaTrack> mediaTracks = Arrays.asList(FAKE_MEDIA_TRACK_AUDIO, FAKE_MEDIA_TRACK_VIDEO);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaStatus.getActiveTrackIds())
        .thenReturn(new long[] {FAKE_MEDIA_TRACK_AUDIO.getId()});
    remoteMediaClientCallback.onStatusUpdated();
    reset(spyTrackSelector);
    reset(mockListener);
    TrackSelectionParameters newParameters =
        new TrackSelectionParameters.Builder().setMaxVideoBitrate(456).build();
    doAnswer(invocation -> {
          CastTrackSelectorRequest request = invocation.getArgument(0);
          return request
              .buildResultUpon()
              .setSelections(ImmutableSet.copyOf(request.trackGroupList))
              .build();
        })
        .when(spyTrackSelector)
        .evaluate(any());
    when(mockRemoteMediaClient.setActiveMediaTracks(any())).thenReturn(mockPendingResult);

    remoteCastPlayer.setTrackSelectionParameters(newParameters);

    verify(spyTrackSelector).evaluate(trackSelectionArgumentCaptor.capture());
    int reason = trackSelectionArgumentCaptor.getValue().trackSelectionRequestReason;
    assertThat(reason).isEqualTo(TRACK_SELECTION_REQUEST_REASON_PARAMETER_CHANGE);
    verify(mockListener).onTrackSelectionParametersChanged(newParameters);
    verify(mockListener).onTracksChanged(tracksArgumentCaptor.capture());
    Tracks tracks = tracksArgumentCaptor.getValue();
    assertThat(tracks.getGroups()).hasSize(2);
    assertThat(tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)).isTrue();
    assertThat(tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)).isTrue();
    verify(mockRemoteMediaClient).setActiveMediaTracks(trackIdsCaptor.capture());
    List<Long> trackIds = Longs.asList(trackIdsCaptor.getValue());
    assertThat(trackIds)
        .containsExactly(FAKE_MEDIA_TRACK_AUDIO.getId(), FAKE_MEDIA_TRACK_VIDEO.getId());
  }

  @Test
  public void mediaQueueChanged_afterOnSessionEnding_doesNotClearTheTimeline() {
    startCastSession();
    List<MediaItem> firstPlaylist = new ArrayList<>();
    String uri1 = "http://www.google.com/video1";
    String uri2 = "http://www.google.com/video2";
    int firstItemId = 33;
    firstPlaylist.add(
        new MediaItem.Builder().setUri(uri1).setMimeType(MimeTypes.APPLICATION_MPD).build());
    firstPlaylist.add(
        new MediaItem.Builder().setUri(uri2).setMimeType(MimeTypes.APPLICATION_MP4).build());
    remoteCastPlayer.setMediaItems(
        firstPlaylist, /* startIndex= */ 1, /* startPositionMs= */ 2000L);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_BUFFERING);
    updateTimeLine(
        firstPlaylist, /* mediaQueueItemIds= */ new int[] {firstItemId, 2}, /* currentItemId= */ 2);
    mediaQueueCallback.mediaQueueChanged();
    clearInvocations(mockListener);
    Timeline initialTimeline = remoteCastPlayer.getCurrentTimeline();

    sessionManagerListener.onSessionEnding(mockCastSession);
    updateTimeLine(
        /* mediaItems= */ ImmutableList.of(),
        /* mediaQueueItemIds= */ new int[] {},
        /* currentItemId= */ C.INDEX_UNSET,
        /* streamTypes= */ new int[] {},
        /* durationsMs= */ new long[] {},
        /* positionMs= */ 0,
        /* notifyStatusUpdate= */ true);
    mediaQueueCallback.mediaQueueChanged();

    Timeline timelineAfterSessionEnd = remoteCastPlayer.getCurrentTimeline();
    verify(mockListener, never()).onTimelineChanged(any(), anyInt());
    assertThat(initialTimeline).isEqualTo(timelineAfterSessionEnd);
  }

  @Test
  public void mediaQueueChanged_whenMediaStatusIsNull_doesNotClearTheTimeline() {
    startCastSession();
    List<MediaItem> firstPlaylist = new ArrayList<>();
    String uri1 = "http://www.google.com/video1";
    String uri2 = "http://www.google.com/video2";
    int firstItemId = 33;
    firstPlaylist.add(
        new MediaItem.Builder().setUri(uri1).setMimeType(MimeTypes.APPLICATION_MPD).build());
    firstPlaylist.add(
        new MediaItem.Builder().setUri(uri2).setMimeType(MimeTypes.APPLICATION_MP4).build());
    remoteCastPlayer.setMediaItems(
        firstPlaylist, /* startIndex= */ 1, /* startPositionMs= */ 2000L);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    updateTimeLine(
        firstPlaylist, /* mediaQueueItemIds= */ new int[] {firstItemId, 2}, /* currentItemId= */ 2);
    clearInvocations(mockListener);
    Timeline initialTimeline = remoteCastPlayer.getCurrentTimeline();

    currentMediaStatus = null;
    remoteQueueItemIds = new int[0];
    mediaQueueCallback.mediaQueueChanged();
    endCastSession(RemoteCastPlayer.APPLICATION_STOPPED);

    verify(mockListener, never()).onTimelineChanged(any(), anyInt());
    assertThat(remoteCastPlayer.getCurrentTimeline()).isEqualTo(initialTimeline);
  }

  @Test
  public void onStatusUpdated_whenMediaStatusBecomesNullDuringActiveSession_clearsTheTimeline() {
    startCastSession();
    List<MediaItem> firstPlaylist = new ArrayList<>();
    String uri1 = "http://www.google.com/video1";
    String uri2 = "http://www.google.com/video2";
    int firstItemId = 33;
    firstPlaylist.add(
        new MediaItem.Builder().setUri(uri1).setMimeType(MimeTypes.APPLICATION_MPD).build());
    firstPlaylist.add(
        new MediaItem.Builder().setUri(uri2).setMimeType(MimeTypes.APPLICATION_MP4).build());
    remoteCastPlayer.setMediaItems(
        firstPlaylist, /* startIndex= */ 1, /* startPositionMs= */ 2000L);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    updateTimeLine(
        firstPlaylist, /* mediaQueueItemIds= */ new int[] {firstItemId, 2}, /* currentItemId= */ 2);
    clearInvocations(mockListener);

    currentMediaStatus = null;
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_IDLE);
    remoteQueueItemIds = new int[0];
    mediaQueueCallback.mediaQueueChanged();
    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.getCurrentTimeline().isEmpty()).isTrue();
    verify(mockListener)
        .onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
  }

  @Test
  public void onSessionEnded_withReasonStopped_notifiesUnavailableWithStoppedReason() {
    startCastSession();
    remoteCastPlayer.setSessionAvailabilityListener(mockSessionAvailabilityListener);

    sessionManagerListener.onSessionEnding(mockCastSession);
    endCastSession(RemoteCastPlayer.SESSION_END_REASON_STOPPED);

    verify(mockSessionAvailabilityListener)
        .onCastSessionUnavailable(SessionAvailabilityListener.SESSION_UNAVAILABLE_REASON_STOPPED);
  }

  @Test
  public void onSessionEnded_withReasonRouteChanged_notifiesUnavailableWithRouteChangedReason() {
    startCastSession();
    remoteCastPlayer.setSessionAvailabilityListener(mockSessionAvailabilityListener);

    sessionManagerListener.onSessionEnding(mockCastSession);
    endCastSession(RemoteCastPlayer.SESSION_END_REASON_ROUTE_CHANGE);

    verify(mockSessionAvailabilityListener)
        .onCastSessionUnavailable(
            SessionAvailabilityListener.SESSION_UNAVAILABLE_REASON_ROUTE_CHANGED);
  }

  @Test
  public void onSessionEnded_withReasonAppStopped_notifiesUnavailableWithAppStoppedReason() {
    startCastSession();
    remoteCastPlayer.setSessionAvailabilityListener(mockSessionAvailabilityListener);

    sessionManagerListener.onSessionEnding(mockCastSession);
    endCastSession(RemoteCastPlayer.APPLICATION_STOPPED);

    verify(mockSessionAvailabilityListener)
        .onCastSessionUnavailable(
            SessionAvailabilityListener.SESSION_UNAVAILABLE_REASON_APP_STOPPED);
  }

  @Test
  public void onSessionSuspended_notifiesUnavailableWithDisconnectedReason() {
    startCastSession();
    remoteCastPlayer.setSessionAvailabilityListener(mockSessionAvailabilityListener);

    suspendCastSession(0);

    verify(mockSessionAvailabilityListener)
        .onCastSessionUnavailable(
            SessionAvailabilityListener.SESSION_UNAVAILABLE_REASON_DISCONNECTED);
  }

  @Test
  public void onSessionStartFailed_activeSession_notifiesUnavailableWithDisconnectedReason() {
    startCastSession();
    remoteCastPlayer.setSessionAvailabilityListener(mockSessionAvailabilityListener);

    sessionManagerListener.onSessionStartFailed(mockCastSession, CastStatusCodes.NETWORK_ERROR);

    assertThat(remoteCastPlayer.isCastSessionAvailable()).isFalse();
    verify(mockSessionAvailabilityListener)
        .onCastSessionUnavailable(
            SessionAvailabilityListener.SESSION_UNAVAILABLE_REASON_DISCONNECTED);
  }

  @Test
  public void onSessionResumeFailed_activeSession_notifiesUnavailableWithDisconnectedReason() {
    startCastSession();
    remoteCastPlayer.setSessionAvailabilityListener(mockSessionAvailabilityListener);

    sessionManagerListener.onSessionResumeFailed(mockCastSession, CastStatusCodes.NETWORK_ERROR);

    assertThat(remoteCastPlayer.isCastSessionAvailable()).isFalse();
    verify(mockSessionAvailabilityListener)
        .onCastSessionUnavailable(
            SessionAvailabilityListener.SESSION_UNAVAILABLE_REASON_DISCONNECTED);
  }

  @Test
  public void onSessionStartFailed_noActiveSession_doesNotNotifyUnavailable() {
    remoteCastPlayer.setSessionAvailabilityListener(mockSessionAvailabilityListener);

    sessionManagerListener.onSessionStartFailed(mockCastSession, CastStatusCodes.NETWORK_ERROR);

    assertThat(remoteCastPlayer.isCastSessionAvailable()).isFalse();
    verify(mockSessionAvailabilityListener, never()).onCastSessionUnavailable(anyInt());
  }

  @Test
  public void onSessionResumeFailed_noActiveSession_doesNotNotifyUnavailable() {
    remoteCastPlayer.setSessionAvailabilityListener(mockSessionAvailabilityListener);

    sessionManagerListener.onSessionResumeFailed(mockCastSession, CastStatusCodes.NETWORK_ERROR);

    assertThat(remoteCastPlayer.isCastSessionAvailable()).isFalse();
    verify(mockSessionAvailabilityListener, never()).onCastSessionUnavailable(anyInt());
  }

  @Test
  @SuppressWarnings("deprecation") // Testing deprecated listener method.
  public void onCastSessionUnavailable_notifiesLegacyListener() {
    startCastSession();
    class LegacyListener implements SessionAvailabilityListener {
      boolean onCastSessionUnavailableCalled = false;

      @Override
      public void onCastSessionUnavailable() {
        onCastSessionUnavailableCalled = true;
      }
    }
    LegacyListener legacyListener = new LegacyListener();
    remoteCastPlayer.setSessionAvailabilityListener(legacyListener);

    sessionManagerListener.onSessionEnding(mockCastSession);
    endCastSession(RemoteCastPlayer.SESSION_END_REASON_STOPPED);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(legacyListener.onCastSessionUnavailableCalled).isTrue();
  }

  @Test
  public void onSessionEnding_withReceiverUpdates_freezesTimelineAndTracks() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    // Set up an active playing session with playlist, tracks, and progress.
    List<MediaTrack> mediaTracks = Collections.singletonList(FAKE_MEDIA_TRACK_AUDIO);
    MediaInfo mediaInfo = new MediaInfo.Builder("contentId").setMediaTracks(mediaTracks).build();
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaStatus.getActiveTrackIds())
        .thenReturn(new long[] {FAKE_MEDIA_TRACK_AUDIO.getId()});
    int[] queueItemIds = new int[] {1};
    remoteQueueItemIds = queueItemIds;
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteStreamPositionMs = 12345L;
    // Trigger callbacks to update the player state.
    mediaQueueCallback.mediaQueueChanged();
    remoteMediaClientCallback.onStatusUpdated();
    progressListener.onProgressUpdated(12345L, 0L);
    shadowOf(Looper.getMainLooper()).idle();
    // Validate the initial player state.
    Timeline originalTimeline = remoteCastPlayer.getCurrentTimeline();
    Tracks originalTracks = remoteCastPlayer.getCurrentTracks();
    boolean originalPlayWhenReady = remoteCastPlayer.getPlayWhenReady();
    long originalPosition = remoteCastPlayer.getCurrentPosition();
    assertThat(originalTimeline.getWindowCount()).isEqualTo(1);
    assertThat(originalTracks.getGroups()).hasSize(1);
    assertThat(originalPlayWhenReady).isTrue();
    assertThat(originalPosition).isEqualTo(12345L);

    // Trigger the session disconnect sequence and simulate background GMS updates.
    sessionManagerListener.onSessionEnding(mockCastSession);
    remoteQueueItemIds = new int[0];
    // Lenient because RemoteCastPlayer should ignore MediaStatus updates while the session is
    // ending.
    lenient()
        .when(mockMediaStatus.getMediaInfo())
        .thenReturn(new MediaInfo.Builder("contentId").build());
    remoteStreamPositionMs = 0L;
    progressListener.onProgressUpdated(0L, 0L);
    mediaQueueCallback.mediaQueueChanged();
    remoteMediaClientCallback.onStatusUpdated();
    shadowOf(Looper.getMainLooper()).idle();

    // Verify that player state parameters remained frozen.
    assertThat(remoteCastPlayer.getCurrentTimeline()).isEqualTo(originalTimeline);
    assertThat(remoteCastPlayer.getCurrentTracks()).isEqualTo(originalTracks);
    assertThat(remoteCastPlayer.getPlayWhenReady()).isEqualTo(originalPlayWhenReady);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(originalPosition);
  }

  @Test
  public void onSessionEnding_withClientSideUpdates_freezesState() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    // Set up an active playing session
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    when(mockMediaStatus.getPlaybackRate()).thenReturn(1.0);
    when(mockMediaStatus.getQueueRepeatMode()).thenReturn(MediaStatus.REPEAT_MODE_REPEAT_OFF);
    remoteMediaClientCallback.onStatusUpdated();

    // Trigger the session disconnect sequence
    sessionManagerListener.onSessionEnding(mockCastSession);
    // Simulate client-side attempts to modify the player state
    remoteCastPlayer.setPlayWhenReady(false);
    remoteCastPlayer.setPlaybackParameters(new PlaybackParameters(2.0f));
    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ALL);
    shadowOf(Looper.getMainLooper()).idle();

    // Verify that the state was frozen and client-side updates were ignored
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
    assertThat(remoteCastPlayer.getPlaybackParameters().speed).isEqualTo(1.0f);
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_OFF);
  }

  @Test
  public void setMediaItems_synchronouslyMasksTimelineBeforeReceiverConfirmation() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);

    remoteCastPlayer.setMediaItems(
        ImmutableList.of(item1, item2), /* startIndex= */ 1, /* startPositionMs= */ 5000L);
    // Simulate an intermediate status update while load is still in-flight; masked timeline must
    // be preserved.
    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItem()).isEqualTo(item2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(5000L);
    verify(mockListener)
        .onTimelineChanged(
            eq(remoteCastPlayer.getCurrentTimeline()),
            eq(Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED));
  }

  @Test
  public void addMediaItems_synchronouslyMasksTimelineAndDefersWhileLoadPending() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    remoteCastPlayer.setMediaItems(ImmutableList.of(item1, item2));

    // Chain addMediaItems before load completes
    remoteCastPlayer.addMediaItems(/* index= */ 1, ImmutableList.of(item3));

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(3);
    Timeline.Window window = new Timeline.Window();
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(0, window).mediaItem)
        .isEqualTo(item1);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(1, window).mediaItem)
        .isEqualTo(item3);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(2, window).mediaItem)
        .isEqualTo(item2);
    verify(mockRemoteMediaClient, never())
        .queueInsertItems(any(MediaQueueItem[].class), anyInt(), any());

    // Confirm receiver IDs for initial load and trigger load completion callback
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 10);

    verify(mockRemoteMediaClient).queueInsertItems(any(MediaQueueItem[].class), eq(20), eq(null));
  }

  @Test
  public void moveMediaItems_synchronouslyMasksTimelineAndDefersWhileQueueOperationPending() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    remoteCastPlayer.setMediaItems(ImmutableList.of(item1, item2, item3));

    // Move item 0 to index 2 while load is pending
    remoteCastPlayer.moveMediaItems(/* fromIndex= */ 0, /* toIndex= */ 1, /* newIndex= */ 2);

    Timeline.Window window = new Timeline.Window();
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(0, window).mediaItem)
        .isEqualTo(item2);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(1, window).mediaItem)
        .isEqualTo(item3);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(2, window).mediaItem)
        .isEqualTo(item1);
    verify(mockRemoteMediaClient, never()).queueReorderItems(any(int[].class), anyInt(), any());

    // Confirm receiver IDs and complete load
    updateTimeLine(
        ImmutableList.of(item1, item2, item3),
        /* mediaQueueItemIds= */ new int[] {10, 20, 30},
        /* currentItemId= */ 10);

    verify(mockRemoteMediaClient)
        .queueReorderItems(eq(new int[] {10}), eq(MediaQueueItem.INVALID_ITEM_ID), eq(null));
  }

  @Test
  public void removeMediaItems_synchronouslyMasksTimelineAndDefersWhileQueueOperationPending() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    remoteCastPlayer.setMediaItems(ImmutableList.of(item1, item2, item3));

    // Remove item 1 while load is pending
    remoteCastPlayer.removeMediaItems(/* fromIndex= */ 1, /* toIndex= */ 2);

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    Timeline.Window window = new Timeline.Window();
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(0, window).mediaItem)
        .isEqualTo(item1);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(1, window).mediaItem)
        .isEqualTo(item3);
    verify(mockRemoteMediaClient, never()).queueRemoveItems(any(int[].class), any());

    // Confirm receiver IDs and complete load
    updateTimeLine(
        ImmutableList.of(item1, item2, item3),
        /* mediaQueueItemIds= */ new int[] {10, 20, 30},
        /* currentItemId= */ 10);

    verify(mockRemoteMediaClient).queueRemoveItems(eq(new int[] {20}), eq(null));
  }

  @Test
  public void seekTo_whileLoadPending_synchronouslyMasksAndDefersQueueJumpToItem() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    remoteCastPlayer.setMediaItems(ImmutableList.of(item1, item2));

    // Seek to item 1 while load is pending
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 3000L);

    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(3000L);
    verify(mockRemoteMediaClient, never()).queueJumpToItem(anyInt(), anyLong(), any());

    // Confirm receiver IDs and complete load
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 10);

    verify(mockRemoteMediaClient).queueJumpToItem(eq(20), eq(3000L), eq(null));
  }

  @Test
  public void
      addMediaItems_withConcurrentRemoteSenderInsertion_preservesMaskedStateAndResolvesShiftedPosition() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    updateTimeLine(
        ImmutableList.of(item1), /* mediaQueueItemIds= */ new int[] {10}, /* currentItemId= */ 10);

    ArgumentCaptor<MediaQueueItem[]> insertedItemsCaptor =
        ArgumentCaptor.forClass(MediaQueueItem[].class);
    when(mockRemoteMediaClient.queueInsertItems(any(MediaQueueItem[].class), anyInt(), any()))
        .thenReturn(mockPendingResult);

    MediaItem localItemA =
        new MediaItem.Builder()
            .setUri("http://www.google.com/localA")
            .setTag("local_tag_A")
            .setMimeType(MimeTypes.APPLICATION_MPD)
            .build();

    // Local sender adds localItemA at index 1 and immediately seeks to it
    remoteCastPlayer.addMediaItems(/* index= */ 1, ImmutableList.of(localItemA));
    verify(mockRemoteMediaClient)
        .queueInsertItems(insertedItemsCaptor.capture(), eq(MediaQueueItem.INVALID_ITEM_ID), any());
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());

    Object optimisticUidA =
        remoteCastPlayer
            .getCurrentTimeline()
            .getWindow(/* windowIndex= */ 1, new Timeline.Window())
            .uid;
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 4000L);

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    verify(mockRemoteMediaClient, never()).queueJumpToItem(anyInt(), anyLong(), any());

    // Another sender (Sender B) concurrently inserts remoteItemB at index 0 before localItemA is
    // confirmed by the receiver.
    MediaItem remoteItemB = createMediaItem(/* mediaQueueItemId= */ 99);
    updateTimeLine(
        ImmutableList.of(remoteItemB, item1),
        /* mediaQueueItemIds= */ new int[] {99, 10},
        /* currentItemId= */ 10);

    // While local operation is in flight, masked timeline replays onto the updated base snapshot
    // so both remoteItemB (index 0) and localItemA (index 2) are present.
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(3);
    assertThat(
            remoteCastPlayer
                .getCurrentTimeline()
                .getWindow(/* windowIndex= */ 2, new Timeline.Window())
                .mediaItem)
        .isEqualTo(localItemA);

    // Receiver now confirms localItemA at index 2 (shifted by remoteItemB at index 0)
    MediaQueueItem confirmedItemA =
        new MediaQueueItem.Builder(insertedItemsCaptor.getValue()[0].getMedia())
            .setItemId(20)
            .build();
    MediaQueueItem queueItemB = mock(MediaQueueItem.class);
    when(queueItemB.getItemId()).thenReturn(99);
    when(queueItemB.getMedia())
        .thenReturn(
            new MediaInfo.Builder("http://www.google.com/video99")
                .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
                .setContentType(MimeTypes.APPLICATION_MPD)
                .build());
    MediaQueueItem queueItem1 = mock(MediaQueueItem.class);
    when(queueItem1.getItemId()).thenReturn(10);
    when(queueItem1.getMedia())
        .thenReturn(
            new MediaInfo.Builder("http://www.google.com/video1")
                .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
                .setContentType(MimeTypes.APPLICATION_MPD)
                .build());
    remoteQueueItemIds = new int[] {99, 10, 20};
    remoteQueueItems = ImmutableList.of(queueItemB, queueItem1, confirmedItemA);
    remoteQueueItemsById.put(99, queueItemB);
    remoteQueueItemsById.put(10, queueItem1);
    remoteQueueItemsById.put(20, confirmedItemA);
    remoteCurrentItemId = 10;

    MediaChannelResult successResult = mock(MediaChannelResult.class);
    when(successResult.getStatus()).thenReturn(new Status(CastStatusCodes.SUCCESS));
    setResultCallbackArgumentCaptor.getValue().onResult(successResult);
    shadowOf(Looper.getMainLooper()).idle();

    // Timeline unmasks to [remoteItemB, item1, localItemA]
    Timeline resolvedTimeline = remoteCastPlayer.getCurrentTimeline();
    assertThat(resolvedTimeline.getWindowCount()).isEqualTo(3);
    Timeline.Window resolvedWindowA =
        resolvedTimeline.getWindow(/* windowIndex= */ 2, new Timeline.Window());
    // Despite shifting from index 1 to index 2, localItemA preserves its optimistic UID and tag
    assertThat(resolvedWindowA.uid).isEqualTo(optimisticUidA);
    assertThat(resolvedWindowA.mediaItem).isEqualTo(localItemA);
    assertThat(resolvedWindowA.mediaItem.localConfiguration.tag).isEqualTo("local_tag_A");
    // Deferred seek targets receiver item ID 20 (index 2), not index 1
    verify(mockRemoteMediaClient).queueJumpToItem(eq(20), eq(4000L), eq(null));
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(2);
  }

  @Test
  public void
      setMediaItems_withDeferredMediaQueueFetches_holdsMaskingAndDrainsPendingSeekWhenQueueFetched() {
    startCastSession();
    MediaItem item0 =
        new MediaItem.Builder().setUri("http://www.google.com/video0").setTag("tag0").build();
    MediaItem item1 =
        new MediaItem.Builder().setUri("http://www.google.com/video1").setTag("tag1").build();
    when(mockRemoteMediaClient.load(any(MediaLoadRequestData.class))).thenReturn(mockPendingResult);
    when(mockRemoteMediaClient.queueJumpToItem(anyInt(), anyLong(), any()))
        .thenReturn(mockPendingResult);

    remoteCastPlayer.setMediaItems(
        ImmutableList.of(item0, item1), /* startIndex= */ 0, /* startPositionMs= */ 5000L);
    Object optimisticUid1 =
        remoteCastPlayer
            .getCurrentTimeline()
            .getWindow(/* windowIndex= */ 1, new Timeline.Window())
            .uid;
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 12000L);

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    ResultCallback<MediaChannelResult> loadCallback = setResultCallbackArgumentCaptor.getValue();

    MediaQueueData queueData = loadArgumentCaptor.getValue().getQueueData();
    MediaQueueItem sentItem0 = queueData.getItems().get(0);
    MediaQueueItem sentItem1 = queueData.getItems().get(1);
    MediaQueueItem confirmedItem0 =
        new MediaQueueItem.Builder(sentItem0.getMedia()).setItemId(100).build();
    MediaQueueItem confirmedItem1 =
        new MediaQueueItem.Builder(sentItem1.getMedia()).setItemId(101).build();

    // Receiver responds to load with itemIds [100, 101], but only item 100 is in MediaStatus
    // initially; item 101 requires an async MediaQueue fetch (getItemAtIndex returns null).
    currentMediaStatus = mockMediaStatus;
    remoteQueueItemIds = new int[] {100, 101};
    remoteCurrentItemId = 100;
    when(mockMediaStatus.getMediaInfo()).thenReturn(confirmedItem0.getMedia());
    remoteQueueItems = ImmutableList.of(confirmedItem0);
    when(mockMediaQueue.getItemAtIndex(eq(1), anyBoolean())).thenReturn(null);

    MediaChannelResult successResult = mock(MediaChannelResult.class);
    when(successResult.getStatus()).thenReturn(new Status(CastStatusCodes.SUCCESS));
    loadCallback.onResult(successResult);
    shadowOf(Looper.getMainLooper()).idle();

    // While item 101 fetch is pending in MediaQueue, timeline masking and pending seek are
    // preserved and queueJumpToItem is not yet dispatched.
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(
            remoteCastPlayer
                .getCurrentTimeline()
                .getWindow(/* windowIndex= */ 1, new Timeline.Window())
                .uid)
        .isEqualTo(optimisticUid1);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(12000L);
    verify(mockRemoteMediaClient, never()).queueJumpToItem(anyInt(), anyLong(), any());

    // Simulate MediaQueue completing the background fetch for item 101 and firing
    // mediaQueueChanged().
    when(mockMediaQueue.getItemAtIndex(eq(1), anyBoolean())).thenReturn(confirmedItem1);
    mediaQueueCallback.mediaQueueChanged();
    shadowOf(Looper.getMainLooper()).idle();

    // Pending seek is drained and dispatched to receiver item ID 101, and timeline unmasks
    // preserving item 1's UID and metadata.
    verify(mockRemoteMediaClient).queueJumpToItem(eq(101), eq(12000L), eq(null));
    Timeline finalTimeline = remoteCastPlayer.getCurrentTimeline();
    assertThat(finalTimeline.getWindowCount()).isEqualTo(2);
    assertThat(finalTimeline.getWindow(/* windowIndex= */ 1, new Timeline.Window()).uid)
        .isEqualTo(optimisticUid1);
    assertThat(finalTimeline.getWindow(/* windowIndex= */ 1, new Timeline.Window()).mediaItem)
        .isEqualTo(item1);
  }

  @Test
  public void setMediaItems_pendingFetchesAndSameWindowSeek_dispatchesSeekImmediately() {
    startCastSession();
    MediaItem item0 =
        new MediaItem.Builder().setUri("http://www.google.com/video0").setTag("tag0").build();
    MediaItem item1 =
        new MediaItem.Builder().setUri("http://www.google.com/video1").setTag("tag1").build();
    when(mockRemoteMediaClient.load(any(MediaLoadRequestData.class))).thenReturn(mockPendingResult);

    remoteCastPlayer.setMediaItems(
        ImmutableList.of(item0, item1), /* startIndex= */ 0, /* startPositionMs= */ 5000L);
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 12000L);
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    ResultCallback<MediaChannelResult> loadCallback = setResultCallbackArgumentCaptor.getValue();
    stubPendingQueueFetchAfterLoad(
        loadArgumentCaptor.getValue(), /* confirmedItemId= */ 100, /* pendingItemId= */ 101);
    loadCallback.onResult(defaultSuccessResult);
    shadowOf(Looper.getMainLooper()).idle();

    verify(mockRemoteMediaClient)
        .seek(
            new MediaSeekOptions.Builder().setPosition(12000L).setIsSeekToInfinite(false).build());
  }

  @Test
  public void seekTo_sameWindowFailsDuringPendingFetches_preservesLoadedTimeline() {
    startCastSession();
    MediaItem oldItem = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item0 =
        new MediaItem.Builder().setUri("http://www.google.com/video0").setTag("tag0").build();
    MediaItem item1 =
        new MediaItem.Builder().setUri("http://www.google.com/video1").setTag("tag1").build();
    updateTimeLine(
        ImmutableList.of(oldItem),
        /* mediaQueueItemIds= */ new int[] {10},
        /* currentItemId= */ 10);
    when(mockRemoteMediaClient.load(any(MediaLoadRequestData.class))).thenReturn(mockPendingResult);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.getApproximateStreamPosition()).thenReturn(5_500L);

    remoteCastPlayer.setMediaItems(
        ImmutableList.of(item0, item1), /* startIndex= */ 0, /* startPositionMs= */ 5_000L);
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 12_000L);
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    ResultCallback<MediaChannelResult> loadCallback = setResultCallbackArgumentCaptor.getValue();
    stubPendingQueueFetchAfterLoad(
        loadArgumentCaptor.getValue(), /* confirmedItemId= */ 100, /* pendingItemId= */ 101);
    loadCallback.onResult(defaultSuccessResult);
    // Same-window seek dispatched immediately; fail it while item 101 fetch is still pending.
    ResultCallback<? super MediaChannelResult> seekCallback =
        pendingResultCallbacks.get(pendingResultCallbacks.size() - 1);
    MediaChannelResult errorResult = mock(MediaChannelResult.class);
    when(errorResult.getStatus()).thenReturn(new Status(CastStatusCodes.FAILED));
    seekCallback.onResult(errorResult);

    // Failed seek must keep the committed [item0, item1] timeline and unmask position.
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItem()).isEqualTo(item0);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(5_500L);
  }

  @Test
  public void seekTo_sameWindowSucceedsDuringPendingFetches_unmasksPosition() {
    startCastSession();
    MediaItem item0 =
        new MediaItem.Builder().setUri("http://www.google.com/video0").setTag("tag0").build();
    MediaItem item1 =
        new MediaItem.Builder().setUri("http://www.google.com/video1").setTag("tag1").build();
    when(mockRemoteMediaClient.load(any(MediaLoadRequestData.class))).thenReturn(mockPendingResult);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);

    remoteCastPlayer.setMediaItems(
        ImmutableList.of(item0, item1), /* startIndex= */ 0, /* startPositionMs= */ 5_000L);
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 12_000L);
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    ResultCallback<MediaChannelResult> loadCallback = setResultCallbackArgumentCaptor.getValue();
    stubPendingQueueFetchAfterLoad(
        loadArgumentCaptor.getValue(), /* confirmedItemId= */ 100, /* pendingItemId= */ 101);
    loadCallback.onResult(defaultSuccessResult);
    ResultCallback<? super MediaChannelResult> seekCallback =
        pendingResultCallbacks.get(pendingResultCallbacks.size() - 1);
    when(mockRemoteMediaClient.getApproximateStreamPosition()).thenReturn(14_500L);
    seekCallback.onResult(defaultSuccessResult);

    // Position must advance with stream position rather than staying frozen at 12_000L while item
    // 101 fetch is still pending.
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(14_500L);
  }

  @Test
  public void onStatusUpdated_exitsLoadingDuringPendingFetches_unmasksPosition() {
    startCastSession();
    MediaItem item0 =
        new MediaItem.Builder().setUri("http://www.google.com/video0").setTag("tag0").build();
    MediaItem item1 =
        new MediaItem.Builder().setUri("http://www.google.com/video1").setTag("tag1").build();
    when(mockRemoteMediaClient.load(any(MediaLoadRequestData.class))).thenReturn(mockPendingResult);

    remoteCastPlayer.setMediaItems(
        ImmutableList.of(item0, item1), /* startIndex= */ 0, /* startPositionMs= */ 5_000L);
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    stubPendingQueueFetchAfterLoad(
        loadArgumentCaptor.getValue(), /* confirmedItemId= */ 100, /* pendingItemId= */ 101);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_LOADING);
    when(mockRemoteMediaClient.getApproximateStreamPosition()).thenReturn(0L);
    setResultCallbackArgumentCaptor.getValue().onResult(defaultSuccessResult);

    // While receiver is still LOADING, startPositionMs remains masked.
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(5_000L);

    // Once receiver transitions to PLAYING, position unmasks even though item 101 is still pending.
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.getApproximateStreamPosition()).thenReturn(6_200L);
    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(6_200L);
  }

  @Test
  public void addMediaItems_masksTimelineImmediately() {
    startCastSession();
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    ImmutableList<MediaItem> mediaItems = ImmutableList.of(mediaItem1, mediaItem2);

    remoteCastPlayer.addMediaItems(mediaItems);

    assertThat(remoteCastPlayer.getMediaItemCount()).isEqualTo(2);
    Timeline timeline = remoteCastPlayer.getCurrentTimeline();
    Timeline.Window window = new Timeline.Window();
    assertThat(timeline.getWindow(/* windowIndex= */ 0, window).mediaItem).isEqualTo(mediaItem1);
    assertThat(timeline.getWindow(/* windowIndex= */ 1, window).mediaItem).isEqualTo(mediaItem2);
  }

  @Test
  public void removeMediaItems_masksTimelineImmediately() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1, 2, 3};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);

    remoteCastPlayer.removeMediaItem(/* index= */ 1);

    assertThat(remoteCastPlayer.getMediaItemCount()).isEqualTo(2);
    Timeline timeline = remoteCastPlayer.getCurrentTimeline();
    Timeline.Window window = new Timeline.Window();
    assertThat(timeline.getWindow(/* windowIndex= */ 0, window).mediaItem)
        .isEqualTo(mediaItems.get(0));
    assertThat(timeline.getWindow(/* windowIndex= */ 1, window).mediaItem)
        .isEqualTo(mediaItems.get(2));
  }

  @Test
  public void moveMediaItem_masksTimelineImmediately() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1, 2, 3};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);

    remoteCastPlayer.moveMediaItem(/* currentIndex= */ 0, /* newIndex= */ 2);

    assertThat(remoteCastPlayer.getMediaItemCount()).isEqualTo(3);
    Timeline timeline = remoteCastPlayer.getCurrentTimeline();
    Timeline.Window window = new Timeline.Window();
    assertThat(timeline.getWindow(/* windowIndex= */ 0, window).mediaItem)
        .isEqualTo(mediaItems.get(1));
    assertThat(timeline.getWindow(/* windowIndex= */ 1, window).mediaItem)
        .isEqualTo(mediaItems.get(2));
    assertThat(timeline.getWindow(/* windowIndex= */ 2, window).mediaItem)
        .isEqualTo(mediaItems.get(0));
  }

  @Test
  public void replaceMediaItems_masksTimelineImmediately() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1, 2, 3};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    addMediaItemsAndUpdateTimeline(mediaItems, mediaQueueItemIds);
    ImmutableList<MediaItem> replacementItems =
        ImmutableList.of(
            createMediaItem(/* mediaQueueItemId= */ 4), createMediaItem(/* mediaQueueItemId= */ 5));

    remoteCastPlayer.replaceMediaItems(/* fromIndex= */ 1, /* toIndex= */ 3, replacementItems);

    assertThat(remoteCastPlayer.getMediaItemCount()).isEqualTo(3);
    Timeline timeline = remoteCastPlayer.getCurrentTimeline();
    Timeline.Window window = new Timeline.Window();
    assertThat(timeline.getWindow(/* windowIndex= */ 0, window).mediaItem)
        .isEqualTo(mediaItems.get(0));
    assertThat(timeline.getWindow(/* windowIndex= */ 1, window).mediaItem)
        .isEqualTo(replacementItems.get(0));
    assertThat(timeline.getWindow(/* windowIndex= */ 2, window).mediaItem)
        .isEqualTo(replacementItems.get(1));
  }

  @Test
  public void addAndRemoveMediaItems_masksTimelineCorrectly() {
    startCastSession();
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    ImmutableList<MediaItem> mediaItems = ImmutableList.of(mediaItem1, mediaItem2);

    remoteCastPlayer.addMediaItems(mediaItems);
    remoteCastPlayer.removeMediaItem(/* index= */ 0);

    assertThat(remoteCastPlayer.getMediaItemCount()).isEqualTo(1);
    Timeline timeline = remoteCastPlayer.getCurrentTimeline();
    Timeline.Window window = new Timeline.Window();
    assertThat(timeline.getWindow(/* windowIndex= */ 0, window).mediaItem).isEqualTo(mediaItem2);
  }

  @Test
  public void addAndMoveMediaItems_masksTimelineCorrectly() {
    startCastSession();
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    ImmutableList<MediaItem> mediaItems = ImmutableList.of(mediaItem1, mediaItem2);

    remoteCastPlayer.addMediaItems(mediaItems);
    remoteCastPlayer.moveMediaItem(/* currentIndex= */ 0, /* newIndex= */ 1);

    assertThat(remoteCastPlayer.getMediaItemCount()).isEqualTo(2);
    Timeline timeline = remoteCastPlayer.getCurrentTimeline();
    Timeline.Window window = new Timeline.Window();
    assertThat(timeline.getWindow(/* windowIndex= */ 0, window).mediaItem).isEqualTo(mediaItem2);
    assertThat(timeline.getWindow(/* windowIndex= */ 1, window).mediaItem).isEqualTo(mediaItem1);
  }

  @Test
  public void addMediaItems_remoteUpdateConfirms_addMoreMediaItems() {
    startCastSession();
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);

    remoteCastPlayer.addMediaItem(mediaItem1);
    updateTimeLine(ImmutableList.of(mediaItem1), new int[] {1}, /* currentItemId= */ 1);
    remoteCastPlayer.addMediaItem(mediaItem2);

    assertThat(remoteCastPlayer.getMediaItemCount()).isEqualTo(2);
    Timeline timeline = remoteCastPlayer.getCurrentTimeline();
    Timeline.Window window = new Timeline.Window();
    assertThat(timeline.getWindow(/* windowIndex= */ 0, window).mediaItem).isEqualTo(mediaItem1);
    assertThat(timeline.getWindow(/* windowIndex= */ 1, window).mediaItem).isEqualTo(mediaItem2);
  }

  @Test
  public void remoteUpdateWithUnexpectedItems_overridesMaskedTimeline() {
    startCastSession();
    MediaItem mediaItem1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem mediaItem2 = createMediaItem(/* mediaQueueItemId= */ 2);
    addMediaItemsAndUpdateTimeline(ImmutableList.of(mediaItem1, mediaItem2), new int[] {1, 2});
    MediaItem unexpectedMediaItem =
        new MediaItem.Builder()
            .setMediaId("http://www.google.com/video3")
            .setUri("http://www.google.com/video3")
            .setMimeType(MimeTypes.APPLICATION_MPD)
            .build();

    remoteCastPlayer.removeMediaItem(/* index= */ 0);
    updateTimeLine(
        ImmutableList.of(mediaItem2, unexpectedMediaItem),
        new int[] {2, 3},
        /* currentItemId= */ 2,
        /* streamTypes= */ new int[] {
          MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED
        },
        /* durationsMs= */ new long[] {0, C.TIME_UNSET},
        /* positionMs= */ C.TIME_UNSET,
        /* notifyStatusUpdate= */ true);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(remoteCastPlayer.getMediaItemCount()).isEqualTo(2);
    Timeline timeline = remoteCastPlayer.getCurrentTimeline();
    Timeline.Window window = new Timeline.Window();
    assertThat(timeline.getWindow(/* windowIndex= */ 0, window).mediaItem).isEqualTo(mediaItem2);
    assertThat(timeline.getWindow(/* windowIndex= */ 1, window).mediaItem)
        .isEqualTo(unexpectedMediaItem);
  }

  @Test
  public void multipleQueueOperations_areSerializedUntilEachResultCallbackCompletes() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    updateTimeLine(
        ImmutableList.of(item1, item2, item3),
        /* mediaQueueItemIds= */ new int[] {10, 20, 30},
        /* currentItemId= */ 10);

    when(mockRemoteMediaClient.queueRemoveItems(any(int[].class), any()))
        .thenReturn(mockPendingResult);
    when(mockRemoteMediaClient.queueReorderItems(any(int[].class), anyInt(), any()))
        .thenReturn(mockPendingResult);
    when(mockRemoteMediaClient.queueJumpToItem(anyInt(), anyLong(), any()))
        .thenReturn(mockPendingResult);

    // Issue 3 queue operations in a single synchronous turn:
    // 1. Remove item3 (index 2 -> receiver ID 30)
    // 2. Move item2 from index 1 to index 0 (before item1 -> receiver ID 10)
    // 3. Seek to item2 at index 0 (receiver ID 20) at position 5000ms
    remoteCastPlayer.removeMediaItem(/* index= */ 2);
    remoteCastPlayer.moveMediaItem(/* currentIndex= */ 1, /* newIndex= */ 0);
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 5000L);

    // Optimistic masked state immediately reflects all 3 operations: [item2, item1], index 0,
    // 5000ms
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(5000L);

    // Only the first queue RPC (queueRemoveItems) is sent immediately; reorder and jump wait
    verify(mockRemoteMediaClient).queueRemoveItems(eq(new int[] {30}), eq(null));
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    verify(mockRemoteMediaClient, never()).queueReorderItems(any(int[].class), anyInt(), any());
    verify(mockRemoteMediaClient, never()).queueJumpToItem(anyInt(), anyLong(), any());

    // Complete remove operation -> dispatches move operation (queueReorderItems), jump still waits
    clearInvocations(mockPendingResult);
    MediaChannelResult successResult = mock(MediaChannelResult.class);
    when(successResult.getStatus()).thenReturn(new Status(CastStatusCodes.SUCCESS));
    setResultCallbackArgumentCaptor.getValue().onResult(successResult);

    verify(mockRemoteMediaClient).queueReorderItems(eq(new int[] {20}), eq(10), eq(null));
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    verify(mockRemoteMediaClient, never()).queueJumpToItem(anyInt(), anyLong(), any());

    // Complete move operation -> dispatches seek operation (queueJumpToItem)
    clearInvocations(mockPendingResult);
    setResultCallbackArgumentCaptor.getValue().onResult(successResult);

    verify(mockRemoteMediaClient).queueJumpToItem(eq(20), eq(5000L), eq(null));
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());

    // Complete seek operation with receiver status updated to [item2, item1] playing item 20
    updateTimeLine(
        ImmutableList.of(item2, item1),
        /* mediaQueueItemIds= */ new int[] {20, 10},
        /* currentItemId= */ 20);
    setResultCallbackArgumentCaptor.getValue().onResult(successResult);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
  }

  @Test
  public void
      seekToWindow_whenReceiverReturnsError_revertsCurrentWindowIndexAndNotifiesListeners() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 10);
    MediaItem timelineItem1 =
        remoteCastPlayer
            .getCurrentTimeline()
            .getWindow(/* windowIndex= */ 0, new Timeline.Window())
            .mediaItem;
    MediaItem timelineItem2 =
        remoteCastPlayer
            .getCurrentTimeline()
            .getWindow(/* windowIndex= */ 1, new Timeline.Window())
            .mediaItem;

    when(mockRemoteMediaClient.queueJumpToItem(anyInt(), anyLong(), any()))
        .thenReturn(mockPendingResult);

    clearInvocations(mockListener);

    // Seek from item1 (index 0) to item2 (index 1)
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 3000L);
    shadowOf(Looper.getMainLooper()).idle();

    // Optimistically reports index 1
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    verify(mockRemoteMediaClient).queueJumpToItem(eq(20), eq(3000L), eq(null));
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    verify(mockListener)
        .onMediaItemTransition(eq(timelineItem2), eq(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK));

    clearInvocations(mockListener);

    // Receiver rejects queueJumpToItem with INVALID_REQUEST (2001) and remains on item 10 (index 0)
    MediaChannelResult errorResult = mock(MediaChannelResult.class);
    when(errorResult.getStatus()).thenReturn(new Status(CastStatusCodes.INVALID_REQUEST));
    setResultCallbackArgumentCaptor.getValue().onResult(errorResult);
    shadowOf(Looper.getMainLooper()).idle();

    // Player reverts currentMediaItemIndex back to 0 and notifies listeners of the adjustment
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
    verify(mockListener)
        .onPositionDiscontinuity(
            any(Player.PositionInfo.class),
            any(Player.PositionInfo.class),
            eq(Player.DISCONTINUITY_REASON_AUTO_TRANSITION));
    verify(mockListener)
        .onMediaItemTransition(eq(timelineItem1), eq(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO));
  }

  @Test
  public void removeMediaItem_currentlyPlayingMediaItem_transitionsToNextItem() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2, item3));
    updateTimeLine(
        ImmutableList.of(item1, item2, item3),
        /* mediaQueueItemIds= */ new int[] {10, 20, 30},
        /* currentItemId= */ 20);

    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentMediaItem()).isEqualTo(item2);
    clearInvocations(mockListener);

    // Remove the currently playing middle item (item2 at index 1)
    remoteCastPlayer.removeMediaItem(/* index= */ 1);
    shadowOf(Looper.getMainLooper()).idle();

    // Optimistic masked state should transition to the NEXT item (item3, now at index 1),
    // not the previous item (item1 at index 0)
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentMediaItem()).isEqualTo(item3);
    verify(mockListener)
        .onMediaItemTransition(eq(item3), eq(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED));
  }

  @Test
  public void
      seekTo_whenReceiverTransitionsThroughLoadingAndUncachedCurrentItem_doesNotBounceWindowIndexToZero() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2, item3));
    updateTimeLine(
        ImmutableList.of(item1, item2, item3),
        /* mediaQueueItemIds= */ new int[] {10, 20, 30},
        /* currentItemId= */ 10);

    when(mockRemoteMediaClient.queueJumpToItem(anyInt(), anyLong(), any()))
        .thenReturn(mockPendingResult);

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    ImmutableList<MediaQueueItem> loadedItems =
        ImmutableList.copyOf(loadArgumentCaptor.getValue().getQueueData().getItems());
    MediaQueueItem queueItem10 =
        new MediaQueueItem.Builder(loadedItems.get(0).getMedia()).setItemId(10).build();
    MediaQueueItem queueItem30 =
        new MediaQueueItem.Builder(loadedItems.get(2).getMedia()).setItemId(30).build();
    remoteQueueItemsById.put(10, queueItem10);
    remoteQueueItemsById.put(30, queueItem30);

    // Seek from index 0 (item 10) to index 2 (item 30).
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 2, /* positionMs= */ 0L);
    shadowOf(Looper.getMainLooper()).idle();
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(2);
    clearInvocations(mockListener);

    // Phase 1: Seek RPC completes while receiver is in LOADING state for item 30 (loadingItemId=30,
    // currentItemId still 10, getCurrentItem() still returns queueItem10, mediaInfo is item 30).
    MediaInfo mediaInfo30 = queueItem30.getMedia();
    when(mockMediaStatus.getLoadingItemId()).thenReturn(30);
    remoteCurrentItemId = 10;
    remoteCurrentItem = queueItem10;
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo30);
    remoteQueueItems = ImmutableList.of(queueItem10);

    MediaChannelResult successResult = mock(MediaChannelResult.class);
    when(successResult.getStatus()).thenReturn(new Status(CastStatusCodes.SUCCESS));
    setResultCallbackArgumentCaptor.getValue().onResult(successResult);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(2);
    verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    verify(mockListener, never()).onMediaItemTransition(any(), anyInt());

    // Phase 2: Receiver finishes loading item 30 (loadingItemId=0, currentItemId=30), but
    // getCurrentItem() returns null because MediaStatus's sparse queueItems window still only
    // contains queueItem10.
    when(mockMediaStatus.getLoadingItemId()).thenReturn(MediaQueueItem.INVALID_ITEM_ID);
    remoteCurrentItemId = 30;
    remoteCurrentItem = null;
    remoteMediaClientCallback.onStatusUpdated();
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(2);
    verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
  }

  @Test
  public void
      setMediaItems_whenLoadResultArrivesBeforeMediaQueueFetchesItemIds_preservesMaskedTimeline() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    when(mockRemoteMediaClient.load(any(MediaLoadRequestData.class))).thenReturn(mockPendingResult);

    remoteCastPlayer.setMediaItems(ImmutableList.of(item1, item2, item3));
    shadowOf(Looper.getMainLooper()).idle();
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(3);
    clearInvocations(mockListener);

    // Load RPC completes and MediaStatus reports active item 1, but MediaQueue has not yet
    // fetched itemIds (itemIds.length == 0 -> hasPendingQueueFetches == true).
    currentMediaStatus = mockMediaStatus;
    when(mockMediaStatus.getMediaInfo())
        .thenReturn(new MediaInfo.Builder(item1.localConfiguration.uri.toString()).build());
    remoteQueueItemIds = new int[0];
    remoteCurrentItemId = 1;
    remoteQueueItems = ImmutableList.of();
    MediaChannelResult successResult = mock(MediaChannelResult.class);
    when(successResult.getStatus()).thenReturn(new Status(CastStatusCodes.SUCCESS));
    setResultCallbackArgumentCaptor.getValue().onResult(successResult);
    shadowOf(Looper.getMainLooper()).idle();

    // Masked 3-item timeline must be preserved rather than dropping to 0 items.
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(3);
    verify(mockListener, never()).onTimelineChanged(any(), anyInt());
  }

  @Test
  public void onSessionEnded_withUnconfirmedMaskedOperations_preservesMaskedTimeline() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1));
    updateTimeLine(
        ImmutableList.of(item1), /* mediaQueueItemIds= */ new int[] {1}, /* currentItemId= */ 1);

    // Enqueue an optimistic addition without confirming it on the receiver before session ends.
    remoteCastPlayer.addMediaItems(ImmutableList.of(item2));
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);

    sessionManagerListener.onSessionEnding(mockCastSession);
    endCastSession(RemoteCastPlayer.SESSION_END_REASON_STOPPED);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    Timeline.Window window = new Timeline.Window();
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(0, window).mediaItem)
        .isEqualTo(item1);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(1, window).mediaItem)
        .isEqualTo(item2);
  }

  @Test
  public void onSessionStarted_afterPreviousSessionEnded_clearsSnapshots() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1));
    updateTimeLine(
        ImmutableList.of(item1), /* mediaQueueItemIds= */ new int[] {1}, /* currentItemId= */ 1);
    sessionManagerListener.onSessionEnding(mockCastSession);
    endCastSession(RemoteCastPlayer.SESSION_END_REASON_STOPPED);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);

    // Join a new Cast session that has no active media status yet.
    CastSession newCastSession = mock(CastSession.class);
    RemoteMediaClient newRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaQueue newMediaQueue = mock(MediaQueue.class);
    when(newCastSession.getRemoteMediaClient()).thenReturn(newRemoteMediaClient);
    when(newRemoteMediaClient.getMediaQueue()).thenReturn(newMediaQueue);
    when(newRemoteMediaClient.getMediaStatus()).thenReturn(null);

    sessionManagerListener.onSessionStarted(newCastSession, /* sessionId= */ "new_session");
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(remoteCastPlayer.getCurrentTimeline().isEmpty()).isTrue();
  }

  @Test
  public void
      queuedOperation_whenTargetItemRemovedOnReceiver_prunesOperationAndDispatchesNextOperation() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    MediaItem item4 = createMediaItem(/* mediaQueueItemId= */ 4);
    updateTimeLine(
        ImmutableList.of(item1, item2, item3, item4),
        /* mediaQueueItemIds= */ new int[] {10, 20, 30, 40},
        /* currentItemId= */ 10);
    when(mockRemoteMediaClient.queueRemoveItems(any(int[].class), any()))
        .thenReturn(mockPendingResult);
    when(mockRemoteMediaClient.queueJumpToItem(anyInt(), anyLong(), any()))
        .thenReturn(mockPendingResult);
    // Enqueue 3 operations:
    // 1. Remove item1 at index 0 (dispatched immediately). Masked timeline becomes [item2, item3,
    //    item4] playing index 0 (item2).
    // 2. Move item2 from index 0 to index 2 (queued). Masked timeline becomes [item3, item4,
    //    item2] playing index 2 (item2).
    // 3. Seek to item4 at index 1 at position 5000ms (queued).
    remoteCastPlayer.removeMediaItem(/* index= */ 0);
    remoteCastPlayer.moveMediaItem(/* currentIndex= */ 0, /* newIndex= */ 2);
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 5000L);
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());

    // Simulate another sender concurrently removing item2 (receiver ID 20) on the receiver, so
    // when the remove operation completes, the receiver timeline only contains [item3, item4].
    clearInvocations(mockPendingResult);
    updateTimeLine(
        ImmutableList.of(item3, item4),
        /* mediaQueueItemIds= */ new int[] {30, 40},
        /* currentItemId= */ 30,
        /* streamTypes= */ new int[] {
          MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED
        },
        /* durationsMs= */ new long[] {20_000, 20_000},
        /* positionMs= */ 0L,
        /* notifyStatusUpdate= */ false);
    MediaChannelResult successResult = mock(MediaChannelResult.class);
    when(successResult.getStatus()).thenReturn(new Status(CastStatusCodes.SUCCESS));
    setResultCallbackArgumentCaptor.getValue().onResult(successResult);
    shadowOf(Looper.getMainLooper()).idle();

    // The move operation targeting missing item2 (ID 20) is pruned without calling
    // queueReorderItems, and the subsequent seek operation targeting item4 (ID 40) is dispatched.
    verify(mockRemoteMediaClient, never()).queueReorderItems(any(int[].class), anyInt(), any());
    verify(mockRemoteMediaClient).queueJumpToItem(eq(40), eq(5000L), eq(null));
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(5000L);
  }

  @Test
  public void
      addMediaItems_twoCallsInQuickSuccessionOnEmptyTimeline_callsLoadThenQueueInsertItems() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);

    remoteCastPlayer.addMediaItems(ImmutableList.of(item1));
    remoteCastPlayer.addMediaItems(ImmutableList.of(item2));
    updateTimeLine(
        ImmutableList.of(item1), /* mediaQueueItemIds= */ new int[] {10}, /* currentItemId= */ 10);

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    Timeline.Window window = new Timeline.Window();
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(0, window).mediaItem)
        .isEqualTo(item1);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(1, window).mediaItem)
        .isEqualTo(item2);
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getQueueData().getItems()).hasSize(1);
    verify(mockRemoteMediaClient)
        .queueInsertItems(
            queueItemsArgumentCaptor.capture(), eq(MediaQueueItem.INVALID_ITEM_ID), eq(null));
    assertThat(queueItemsArgumentCaptor.getValue()).hasLength(1);
    assertThat(queueItemsArgumentCaptor.getValue()[0].getMedia().getContentId())
        .isEqualTo(item2.localConfiguration.uri.toString());
  }

  @Test
  public void addMediaItems_onEmptyTimelineFollowedBySeekTo_callsLoadThenSeek() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);

    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 5000L);
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 10);

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(5000L);
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getQueueData().getItems()).hasSize(2);
    verify(mockRemoteMediaClient).queueJumpToItem(eq(20), eq(5000L), eq(null));
  }

  @Test
  public void addMediaItems_afterClearMediaItems_callsLoadOnRemoteMediaClient() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    updateTimeLine(
        ImmutableList.of(item1), /* mediaQueueItemIds= */ new int[] {10}, /* currentItemId= */ 10);

    remoteCastPlayer.clearMediaItems();
    remoteCastPlayer.addMediaItems(ImmutableList.of(item2));
    updateTimeLine(
        ImmutableList.of(),
        /* mediaQueueItemIds= */ new int[0],
        /* currentItemId= */ MediaQueueItem.INVALID_ITEM_ID);

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    Timeline.Window window = new Timeline.Window();
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(0, window).mediaItem)
        .isEqualTo(item2);
    verify(mockRemoteMediaClient).queueRemoveItems(eq(new int[] {10}), eq(null));
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getQueueData().getItems()).hasSize(1);
    assertThat(
            loadArgumentCaptor
                .getValue()
                .getQueueData()
                .getItems()
                .get(0)
                .getMedia()
                .getContentId())
        .isEqualTo(item2.localConfiguration.uri.toString());
  }

  @Test
  public void addMediaItems_whenReceiverClearedWhileQueued_callsLoadWithCurrentPlayerState() {
    startCastSession();
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 10);

    remoteCastPlayer.removeMediaItem(/* index= */ 0);
    remoteCastPlayer.setPlayWhenReady(false);
    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ALL);
    remoteCastPlayer.addMediaItems(/* index= */ 0, ImmutableList.of(item3));
    currentMediaStatus = null;
    updateTimeLine(
        ImmutableList.of(),
        /* mediaQueueItemIds= */ new int[0],
        /* currentItemId= */ MediaQueueItem.INVALID_ITEM_ID);

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    Timeline.Window window = new Timeline.Window();
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(0, window).mediaItem)
        .isEqualTo(item3);
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getAutoplay()).isFalse();
    assertThat(loadArgumentCaptor.getValue().getQueueData().getRepeatMode())
        .isEqualTo(MediaStatus.REPEAT_MODE_REPEAT_ALL);
    assertThat(loadArgumentCaptor.getValue().getQueueData().getItems()).hasSize(1);
    assertThat(
            loadArgumentCaptor
                .getValue()
                .getQueueData()
                .getItems()
                .get(0)
                .getMedia()
                .getContentId())
        .isEqualTo(item3.localConfiguration.uri.toString());
  }

  @SuppressWarnings("deprecation") // Verifies deprecated Listener.onPlayerStateChanged.
  @Test
  public void onStatusUpdated_whenQueueEndsNaturally_retainsTimelineAndTransitionsToStateEnded() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L, 20_000L},
        /* positionMs= */ 15_000L,
        /* notifyStatusUpdate= */ true);
    clearInvocations(mockListener);

    simulateNaturalQueueEnd();

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_ENDED);
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
    assertThat(remoteCastPlayer.isPlaying()).isFalse();
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentMediaItem()).isEqualTo(item2);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(20_000L);
    verify(mockListener).onPlayerStateChanged(true, Player.STATE_ENDED);
    verify(mockListener).onPlaybackStateChanged(Player.STATE_ENDED);
    verify(mockListener).onIsPlayingChanged(false);
    verify(mockListener, never()).onTimelineChanged(any(), anyInt());
    verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
    verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    verify(mockListener, never()).onPlayWhenReadyChanged(anyBoolean(), anyInt());
    verify(mockListener, never()).onAvailableCommandsChanged(any());
  }

  @Test
  public void
      onStatusUpdated_whenQueueEndsWithUnsetDuration_fallsBackToApproximateStreamPosition() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1));
    updateTimeLine(
        ImmutableList.of(item1),
        /* mediaQueueItemIds= */ new int[] {10},
        /* currentItemId= */ 10,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {C.TIME_UNSET},
        /* positionMs= */ 12_000L,
        /* notifyStatusUpdate= */ true);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_IDLE);
    when(mockRemoteMediaClient.getIdleReason()).thenReturn(MediaStatus.IDLE_REASON_FINISHED);
    remoteStreamPositionMs = 42_000L;
    when(mockMediaStatus.getLoadingItemId()).thenReturn(MediaQueueItem.INVALID_ITEM_ID);

    updateTimeLine(
        ImmutableList.of(),
        /* mediaQueueItemIds= */ new int[0],
        /* currentItemId= */ MediaQueueItem.INVALID_ITEM_ID);

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_ENDED);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(42_000L);
  }

  @SuppressWarnings("deprecation") // Verifies deprecated Listener methods.
  @Test
  public void onStatusUpdated_whenQueueEndsWhileOnEarlierWindow_advancesToLastWindow() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 10,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L, 20_000L},
        /* positionMs= */ 5_000L,
        /* notifyStatusUpdate= */ true);
    clearInvocations(mockListener);

    simulateNaturalQueueEnd();

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_ENDED);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentMediaItem()).isEqualTo(item2);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(20_000L);
    verify(mockListener).onPositionDiscontinuity(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    verify(mockListener).onMediaItemTransition(item2, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO);
    verify(mockListener).onPlaybackStateChanged(Player.STATE_ENDED);
  }

  @Test
  public void onStatusUpdated_whenItemFinishesAndNextItemLoads_doesNotTransitionToStateEnded() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 10);
    // Item 10 finishes and item 20 is loading.
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_IDLE);
    // Lenient because CastUtils.hasQueueEnded() short-circuits when loadingItemId is valid.
    lenient()
        .when(mockRemoteMediaClient.getIdleReason())
        .thenReturn(MediaStatus.IDLE_REASON_FINISHED);
    remoteCurrentItemId = MediaQueueItem.INVALID_ITEM_ID;
    when(mockMediaStatus.getLoadingItemId()).thenReturn(20);
    remoteCurrentItem = null;

    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
  }

  @Test
  public void
      onStatusUpdated_whenAllItemsRemovedByAnotherSender_clearsTimelineAndTransitionsToStateIdle() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_IDLE);
    when(mockRemoteMediaClient.getIdleReason()).thenReturn(MediaStatus.IDLE_REASON_NONE);

    updateTimeLine(
        ImmutableList.of(),
        /* mediaQueueItemIds= */ new int[0],
        /* currentItemId= */ MediaQueueItem.INVALID_ITEM_ID);

    assertThat(remoteCastPlayer.getCurrentTimeline().isEmpty()).isTrue();
    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
  }

  @SuppressWarnings("deprecation") // Verifies deprecated Listener methods.
  @Test
  public void seekTo_afterQueueEnded_transitionsToBufferingAndLoadsTimelineAtTargetPosition() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L, 20_000L},
        /* positionMs= */ 15_000L,
        /* notifyStatusUpdate= */ true);
    Object uid0 = remoteCastPlayer.getCurrentTimeline().getWindow(0, new Timeline.Window()).uid;
    Object uid1 = remoteCastPlayer.getCurrentTimeline().getWindow(1, new Timeline.Window()).uid;
    simulateNaturalQueueEnd();
    clearInvocations(mockRemoteMediaClient, mockListener);

    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 3_000L);

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_BUFFERING);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(3_000L);
    Player.PositionInfo expectedOldPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid1,
            /* mediaItemIndex= */ 1,
            item2,
            /* periodUid= */ uid1,
            /* periodIndex= */ 1,
            /* positionMs= */ 20_000L,
            /* contentPositionMs= */ 20_000L,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo expectedNewPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid0,
            /* mediaItemIndex= */ 0,
            item1,
            /* periodUid= */ uid0,
            /* periodIndex= */ 0,
            /* positionMs= */ 3_000L,
            /* contentPositionMs= */ 3_000L,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    verify(mockListener).onPositionDiscontinuity(Player.DISCONTINUITY_REASON_SEEK);
    verify(mockListener)
        .onPositionDiscontinuity(
            expectedOldPosition, expectedNewPosition, Player.DISCONTINUITY_REASON_SEEK);
    verify(mockListener).onMediaItemTransition(item1, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK);
    verify(mockListener).onMediaMetadataChanged(item1.mediaMetadata);
    verify(mockListener).onPlayerStateChanged(true, Player.STATE_BUFFERING);
    verify(mockListener).onPlaybackStateChanged(Player.STATE_BUFFERING);
    verify(mockListener)
        .onAvailableCommandsChanged(
            createWithDefaultCommands(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT));
    verify(mockListener, never()).onTimelineChanged(any(), anyInt());
    verify(mockListener, never()).onIsPlayingChanged(anyBoolean());
    verify(mockRemoteMediaClient, never()).queueJumpToItem(anyInt(), anyLong(), any());
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    MediaLoadRequestData requestData = loadArgumentCaptor.getValue();
    assertThat(requestData.getCurrentTime()).isEqualTo(3_000L);
    assertThat(requestData.getAutoplay()).isTrue();
    assertThat(requestData.getQueueData().getStartIndex()).isEqualTo(0);
    assertThat(requestData.getQueueData().getItems()).hasSize(2);
    assertThat(requestData.getMediaInfo())
        .isEqualTo(requestData.getQueueData().getItems().get(0).getMedia());
  }

  @SuppressWarnings("deprecation") // Verifies deprecated Listener methods.
  @Test
  public void seekToDefaultPosition_afterQueueEnded_reloadsSameWindowWithoutMediaItemTransition() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L, 20_000L},
        /* positionMs= */ 15_000L,
        /* notifyStatusUpdate= */ true);
    Object uid1 = remoteCastPlayer.getCurrentTimeline().getWindow(1, new Timeline.Window()).uid;
    simulateNaturalQueueEnd();
    clearInvocations(mockRemoteMediaClient, mockListener);

    remoteCastPlayer.seekToDefaultPosition();

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_BUFFERING);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(0L);
    Player.PositionInfo expectedOldPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid1,
            /* mediaItemIndex= */ 1,
            item2,
            /* periodUid= */ uid1,
            /* periodIndex= */ 1,
            /* positionMs= */ 20_000L,
            /* contentPositionMs= */ 20_000L,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo expectedNewPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid1,
            /* mediaItemIndex= */ 1,
            item2,
            /* periodUid= */ uid1,
            /* periodIndex= */ 1,
            /* positionMs= */ 0L,
            /* contentPositionMs= */ 0L,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    verify(mockListener).onPositionDiscontinuity(Player.DISCONTINUITY_REASON_SEEK);
    verify(mockListener)
        .onPositionDiscontinuity(
            expectedOldPosition, expectedNewPosition, Player.DISCONTINUITY_REASON_SEEK);
    verify(mockListener).onPlayerStateChanged(true, Player.STATE_BUFFERING);
    verify(mockListener).onPlaybackStateChanged(Player.STATE_BUFFERING);
    verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
    verify(mockListener, never()).onMediaMetadataChanged(any());
    verify(mockListener, never()).onTimelineChanged(any(), anyInt());
    verify(mockListener, never()).onAvailableCommandsChanged(any());
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    MediaLoadRequestData requestData = loadArgumentCaptor.getValue();
    assertThat(requestData.getQueueData().getStartIndex()).isEqualTo(1);
    assertThat(requestData.getQueueData().getStartTime())
        .isEqualTo(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED);
    assertThat(requestData.getMediaInfo())
        .isEqualTo(requestData.getQueueData().getItems().get(1).getMedia());
    assertThat(requestData.getCurrentTime())
        .isEqualTo(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED);
  }

  @Test
  public void
      onStatusUpdated_whileReloadFromQueueEndInFlight_remainsInStateBufferingAtTargetPosition() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L, 20_000L},
        /* positionMs= */ 15_000L,
        /* notifyStatusUpdate= */ true);
    simulateNaturalQueueEnd();
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 3_000L);
    clearInvocations(mockListener);

    // Receiver fires an intermediate status update while still reporting IDLE/FINISHED before the
    // load() call has populated the new queue.
    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_BUFFERING);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(3_000L);
    verify(mockListener, never()).onPlaybackStateChanged(anyInt());
    verify(mockListener, never()).onTimelineChanged(any(), anyInt());
    verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
  }

  @Test
  public void
      onStatusUpdatedAndLoadResult_whileMediaQueueFetchesPendingAfterReloadFromQueueEnd_preservesTargetWindowAndPosition() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L, 20_000L},
        /* positionMs= */ 15_000L,
        /* notifyStatusUpdate= */ true);
    simulateNaturalQueueEnd();
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 3_000L);
    ResultCallback<? super MediaChannelResult> reloadCallback =
        pendingResultCallbacks.get(pendingResultCallbacks.size() - 1);
    MediaInfo loadedItem0MediaInfo = sentQueueItems.get(sentQueueItems.size() - 2).getMedia();
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_LOADING);
    remoteCurrentItemId = 100;
    when(mockMediaStatus.getMediaInfo()).thenReturn(loadedItem0MediaInfo);
    remoteQueueItemIds = new int[0];
    clearInvocations(mockListener);

    // Cast SDK processes MEDIA_STATUS for the load() response (updating MediaStatus to LOADING and
    // firing status callbacks before resolving the load PendingResult) while MediaQueue is still
    // fetching the new queue item IDs.
    remoteMediaClientCallback.onQueueStatusUpdated();
    remoteMediaClientCallback.onStatusUpdated();
    reloadCallback.onResult(defaultSuccessResult);

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_BUFFERING);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(3_000L);
    verify(mockListener, never()).onPlaybackStateChanged(anyInt());
    verify(mockListener, never()).onTimelineChanged(any(), anyInt());
    verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
  }

  @SuppressWarnings("deprecation") // Verifies deprecated Listener.onPlayerStateChanged.
  @Test
  public void
      onStatusUpdated_afterSeekReloadsEndedQueue_transitionsToReadyAndPreservesWindowUids() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L, 20_000L},
        /* positionMs= */ 15_000L,
        /* notifyStatusUpdate= */ true);
    Object uid0 = remoteCastPlayer.getCurrentTimeline().getWindow(0, new Timeline.Window()).uid;
    Object uid1 = remoteCastPlayer.getCurrentTimeline().getWindow(1, new Timeline.Window()).uid;
    simulateNaturalQueueEnd();
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 3_000L);
    clearInvocations(mockListener);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);

    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {100, 200},
        /* currentItemId= */ 100,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L, 20_000L},
        /* positionMs= */ 3_000L,
        /* notifyStatusUpdate= */ true);

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_READY);
    assertThat(remoteCastPlayer.isPlaying()).isTrue();
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(0, new Timeline.Window()).uid)
        .isEqualTo(uid0);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(1, new Timeline.Window()).uid)
        .isEqualTo(uid1);
    verify(mockListener).onPlayerStateChanged(true, Player.STATE_READY);
    verify(mockListener).onPlaybackStateChanged(Player.STATE_READY);
    verify(mockListener).onIsPlayingChanged(true);
    verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
    verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
  }

  @SuppressWarnings("deprecation") // Verifies deprecated Listener methods.
  @Test
  public void
      seekTo_afterQueueEndedWhenReloadFails_revertsToStateEndedAndPreviousWindowAndPosition() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L, 20_000L},
        /* positionMs= */ 15_000L,
        /* notifyStatusUpdate= */ true);
    simulateNaturalQueueEnd();
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 3_000L);
    ResultCallback<? super MediaChannelResult> reloadCallback =
        pendingResultCallbacks.get(pendingResultCallbacks.size() - 1);
    clearInvocations(mockListener);
    MediaChannelResult errorResult = mock(MediaChannelResult.class);
    when(errorResult.getStatus()).thenReturn(new Status(CastStatusCodes.FAILED));

    reloadCallback.onResult(errorResult);

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_ENDED);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(20_000L);
    verify(mockListener).onPlayerStateChanged(true, Player.STATE_ENDED);
    verify(mockListener).onPlaybackStateChanged(Player.STATE_ENDED);
    verify(mockListener).onPositionDiscontinuity(Player.DISCONTINUITY_REASON_AUTO_TRANSITION);
    verify(mockListener).onMediaItemTransition(item2, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO);
    verify(mockListener).onMediaMetadataChanged(item2.mediaMetadata);
    verify(mockListener)
        .onAvailableCommandsChanged(createWithDefaultCommands(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM));
  }

  @SuppressWarnings("deprecation") // Verifies deprecated Listener methods.
  @Test
  public void setMediaItems_afterQueueEnded_transitionsToBufferingAndLoadsNewTimeline() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    MediaItem item4 = createMediaItem(/* mediaQueueItemId= */ 4);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);
    simulateNaturalQueueEnd();
    clearInvocations(mockRemoteMediaClient, mockListener);

    remoteCastPlayer.setMediaItems(
        ImmutableList.of(item3, item4), /* startIndex= */ 1, /* startPositionMs= */ 5_000L);

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_BUFFERING);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentMediaItem()).isEqualTo(item4);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(5_000L);
    verify(mockListener)
        .onTimelineChanged(
            remoteCastPlayer.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verify(mockListener).onPositionDiscontinuity(Player.DISCONTINUITY_REASON_REMOVE);
    verify(mockListener)
        .onMediaItemTransition(item4, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED);
    verify(mockListener).onMediaMetadataChanged(item4.mediaMetadata);
    verify(mockListener).onPlayerStateChanged(true, Player.STATE_BUFFERING);
    verify(mockListener).onPlaybackStateChanged(Player.STATE_BUFFERING);
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    MediaLoadRequestData requestData = loadArgumentCaptor.getValue();
    assertThat(requestData.getQueueData().getItems()).hasSize(2);
    assertThat(requestData.getQueueData().getStartIndex()).isEqualTo(1);
    assertThat(requestData.getCurrentTime()).isEqualTo(5_000L);
  }

  @Test
  public void setMediaItems_withDefaultPositionAfterQueueEnded_passesPlayPositionUnassigned() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem liveItem =
        createMediaItem(/* mediaQueueItemId= */ 2)
            .buildUpon()
            .setLiveConfiguration(new MediaItem.LiveConfiguration.Builder().build())
            .build();
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1));
    updateTimeLine(
        ImmutableList.of(item1), /* mediaQueueItemIds= */ new int[] {10}, /* currentItemId= */ 10);
    simulateNaturalQueueEnd();
    clearInvocations(mockRemoteMediaClient, mockListener);

    remoteCastPlayer.setMediaItems(ImmutableList.of(liveItem));

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_BUFFERING);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(0L);
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    MediaLoadRequestData requestData = loadArgumentCaptor.getValue();
    assertThat(requestData.getQueueData().getStartIndex()).isEqualTo(0);
    assertThat(requestData.getQueueData().getStartTime())
        .isEqualTo(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED);
    assertThat(requestData.getCurrentTime())
        .isEqualTo(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED);
  }

  @Test
  public void addMediaItems_afterQueueEnded_updatesTimelineLocallyInStateEnded() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);
    simulateNaturalQueueEnd();
    clearInvocations(mockRemoteMediaClient, mockListener);

    remoteCastPlayer.addMediaItems(ImmutableList.of(item3));

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_ENDED);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(3);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    verify(mockListener)
        .onTimelineChanged(
            remoteCastPlayer.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verify(mockListener)
        .onAvailableCommandsChanged(
            createWithDefaultCommands(
                COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                COMMAND_SEEK_TO_NEXT));
    verify(mockListener, never()).onPlaybackStateChanged(anyInt());
    verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
    verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    verify(mockRemoteMediaClient, never()).queueInsertItems(any(), anyInt(), any());
    verify(mockRemoteMediaClient, never()).load(any(MediaLoadRequestData.class));
  }

  @Test
  public void seekTo_afterAddMediaItemsOnEndedQueue_reloadsUpdatedTimeline() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);
    simulateNaturalQueueEnd();
    remoteCastPlayer.addMediaItems(ImmutableList.of(item3));
    clearInvocations(mockRemoteMediaClient);

    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 2, /* positionMs= */ 0L);

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    MediaLoadRequestData requestData = loadArgumentCaptor.getValue();
    assertThat(requestData.getQueueData().getItems()).hasSize(3);
    assertThat(requestData.getQueueData().getStartIndex()).isEqualTo(2);
    assertThat(requestData.getMediaInfo())
        .isEqualTo(requestData.getQueueData().getItems().get(2).getMedia());
    assertThat(requestData.getQueueData().getItems().get(2).getMedia().getContentId())
        .isEqualTo(item3.localConfiguration.uri.toString());
  }

  @Test
  public void moveMediaItem_afterQueueEnded_updatesTimelineLocallyInStateEnded() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);
    simulateNaturalQueueEnd();
    clearInvocations(mockRemoteMediaClient, mockListener);

    remoteCastPlayer.moveMediaItem(/* currentIndex= */ 1, /* newIndex= */ 0);

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_ENDED);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
    Timeline.Window window = new Timeline.Window();
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(0, window).mediaItem)
        .isEqualTo(item2);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindow(1, window).mediaItem)
        .isEqualTo(item1);
    verify(mockListener)
        .onTimelineChanged(
            remoteCastPlayer.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verify(mockListener)
        .onAvailableCommandsChanged(
            createWithDefaultCommands(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT));
    verify(mockListener, never()).onPlaybackStateChanged(anyInt());
    verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
    verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    verify(mockRemoteMediaClient, never()).queueReorderItems(any(), anyInt(), any());
    verify(mockRemoteMediaClient, never()).load(any(MediaLoadRequestData.class));
  }

  @Test
  public void seekToDefaultPosition_afterMoveMediaItemOnEndedQueue_reloadsUpdatedTimeline() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);
    simulateNaturalQueueEnd();
    remoteCastPlayer.moveMediaItem(/* currentIndex= */ 1, /* newIndex= */ 0);
    clearInvocations(mockRemoteMediaClient);

    remoteCastPlayer.seekToDefaultPosition();

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    MediaLoadRequestData requestData = loadArgumentCaptor.getValue();
    assertThat(requestData.getQueueData().getItems()).hasSize(2);
    assertThat(requestData.getQueueData().getStartIndex()).isEqualTo(0);
    assertThat(requestData.getQueueData().getItems().get(0).getMedia().getContentId())
        .isEqualTo(item2.localConfiguration.uri.toString());
    assertThat(requestData.getQueueData().getItems().get(1).getMedia().getContentId())
        .isEqualTo(item1.localConfiguration.uri.toString());
  }

  @Test
  public void removeMediaItem_afterQueueEnded_updatesTimelineLocallyInStateEnded() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);
    simulateNaturalQueueEnd();
    clearInvocations(mockRemoteMediaClient, mockListener);

    remoteCastPlayer.removeMediaItem(/* index= */ 0);

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_ENDED);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(remoteCastPlayer.getCurrentMediaItem()).isEqualTo(item2);
    verify(mockListener)
        .onTimelineChanged(
            remoteCastPlayer.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verify(mockListener).onAvailableCommandsChanged(createWithDefaultCommands());
    verify(mockListener, never()).onPlaybackStateChanged(anyInt());
    verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
    verify(mockListener, never()).onPositionDiscontinuity(any(), any(), anyInt());
    verify(mockRemoteMediaClient, never()).queueRemoveItems(any(), any());
    verify(mockRemoteMediaClient, never()).load(any(MediaLoadRequestData.class));
  }

  @SuppressWarnings("deprecation") // Verifies deprecated Listener.onPositionDiscontinuity(int).
  @Test
  public void removeMediaItem_ofCurrentlyEndedItem_transitionsToRemainingItemLocallyInStateEnded() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L, 20_000L},
        /* positionMs= */ 15_000L,
        /* notifyStatusUpdate= */ true);
    Object uid0 = remoteCastPlayer.getCurrentTimeline().getWindow(0, new Timeline.Window()).uid;
    Object uid1 = remoteCastPlayer.getCurrentTimeline().getWindow(1, new Timeline.Window()).uid;
    simulateNaturalQueueEnd();
    clearInvocations(mockRemoteMediaClient, mockListener);

    remoteCastPlayer.removeMediaItem(/* index= */ 1);

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_ENDED);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(remoteCastPlayer.getCurrentMediaItem()).isEqualTo(item1);
    Player.PositionInfo expectedOldPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid1,
            /* mediaItemIndex= */ 1,
            item2,
            /* periodUid= */ uid1,
            /* periodIndex= */ 1,
            /* positionMs= */ 20_000L,
            /* contentPositionMs= */ 20_000L,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo expectedNewPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid0,
            /* mediaItemIndex= */ 0,
            item1,
            /* periodUid= */ uid0,
            /* periodIndex= */ 0,
            /* positionMs= */ 10_000L,
            /* contentPositionMs= */ 10_000L,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    verify(mockListener)
        .onTimelineChanged(
            remoteCastPlayer.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verify(mockListener).onPositionDiscontinuity(Player.DISCONTINUITY_REASON_REMOVE);
    verify(mockListener)
        .onPositionDiscontinuity(
            expectedOldPosition, expectedNewPosition, Player.DISCONTINUITY_REASON_REMOVE);
    verify(mockListener)
        .onMediaItemTransition(item1, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED);
    verify(mockListener).onMediaMetadataChanged(item1.mediaMetadata);
    verify(mockListener).onAvailableCommandsChanged(createWithDefaultCommands());
    verify(mockListener, never()).onPlaybackStateChanged(anyInt());
    verify(mockRemoteMediaClient, never()).queueRemoveItems(any(), any());
    verify(mockRemoteMediaClient, never()).load(any(MediaLoadRequestData.class));
  }

  @Test
  public void seekToDefaultPosition_afterRemoveMediaItemOnEndedQueue_reloadsUpdatedTimeline() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);
    simulateNaturalQueueEnd();
    remoteCastPlayer.removeMediaItem(/* index= */ 0);
    clearInvocations(mockRemoteMediaClient);

    remoteCastPlayer.seekToDefaultPosition();

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    MediaLoadRequestData requestData = loadArgumentCaptor.getValue();
    assertThat(requestData.getQueueData().getItems()).hasSize(1);
    assertThat(requestData.getQueueData().getStartIndex()).isEqualTo(0);
    assertThat(requestData.getQueueData().getItems().get(0).getMedia().getContentId())
        .isEqualTo(item2.localConfiguration.uri.toString());
  }

  @Test
  public void seekTo_queuedForItemRemovedBeforeQueueEnded_dropsSeekWithoutReloading() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2, item3));
    updateTimeLine(
        ImmutableList.of(item1, item2, item3),
        /* mediaQueueItemIds= */ new int[] {10, 20, 30},
        /* currentItemId= */ 10,
        new int[] {
          MediaInfo.STREAM_TYPE_BUFFERED,
          MediaInfo.STREAM_TYPE_BUFFERED,
          MediaInfo.STREAM_TYPE_BUFFERED
        },
        /* durationsMs= */ new long[] {10_000L, 60_000L, 30_000L},
        /* positionMs= */ 9_000L,
        /* notifyStatusUpdate= */ true);
    when(mockRemoteMediaClient.queueRemoveItems(any(int[].class), any()))
        .thenReturn(mockPendingResult);

    // Dispatch removeMediaItem(2) (stays in flight) and queue seekTo(1, 45_000L) behind it.
    remoteCastPlayer.removeMediaItem(/* index= */ 2);
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 45_000L);
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());

    // Another sender removes item2 while item1 finishes and the queue ends with only [item1].
    updateTimeLine(
        ImmutableList.of(item1),
        /* mediaQueueItemIds= */ new int[] {10},
        /* currentItemId= */ 10,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L},
        /* positionMs= */ 9_500L,
        /* notifyStatusUpdate= */ true);
    simulateNaturalQueueEnd();
    clearInvocations(mockRemoteMediaClient);

    setResultCallbackArgumentCaptor.getValue().onResult(defaultSuccessResult);

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_ENDED);
    assertThat(remoteCastPlayer.getCurrentMediaItem()).isEqualTo(item1);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(10_000L);
    verify(mockRemoteMediaClient, never()).load(any(MediaLoadRequestData.class));
  }

  @Test
  public void replaceMediaItems_afterQueueEnded_updatesTimelineLocallyInStateEnded() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);
    simulateNaturalQueueEnd();
    clearInvocations(mockRemoteMediaClient, mockListener);

    remoteCastPlayer.replaceMediaItems(
        /* fromIndex= */ 0, /* toIndex= */ 2, ImmutableList.of(item3));

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_ENDED);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(remoteCastPlayer.getCurrentMediaItem()).isEqualTo(item3);
    verify(mockListener, never()).onPlaybackStateChanged(anyInt());
    verify(mockRemoteMediaClient, never()).queueInsertItems(any(), anyInt(), any());
    verify(mockRemoteMediaClient, never()).queueRemoveItems(any(), any());
    verify(mockRemoteMediaClient, never()).load(any(MediaLoadRequestData.class));
  }

  @SuppressWarnings("deprecation") // Verifies deprecated Listener methods.
  @Test
  public void
      clearMediaItems_afterQueueEnded_clearsTimelineAndTransitionsToStateIdleWithoutRemoteCall() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L, 20_000L},
        /* positionMs= */ 15_000L,
        /* notifyStatusUpdate= */ true);
    Object uid1 = remoteCastPlayer.getCurrentTimeline().getWindow(1, new Timeline.Window()).uid;
    simulateNaturalQueueEnd();
    clearInvocations(mockRemoteMediaClient, mockListener);

    remoteCastPlayer.clearMediaItems();

    assertThat(remoteCastPlayer.getCurrentTimeline().isEmpty()).isTrue();
    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
    Player.PositionInfo expectedOldPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid1,
            /* mediaItemIndex= */ 1,
            item2,
            /* periodUid= */ uid1,
            /* periodIndex= */ 1,
            /* positionMs= */ 20_000L,
            /* contentPositionMs= */ 20_000L,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo expectedNewPosition =
        new Player.PositionInfo(
            /* windowUid= */ null,
            /* mediaItemIndex= */ 0,
            /* mediaItem= */ null,
            /* periodUid= */ null,
            /* periodIndex= */ 0,
            /* positionMs= */ 0L,
            /* contentPositionMs= */ 0L,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    verify(mockListener)
        .onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verify(mockListener).onPositionDiscontinuity(Player.DISCONTINUITY_REASON_REMOVE);
    verify(mockListener)
        .onPositionDiscontinuity(
            expectedOldPosition, expectedNewPosition, Player.DISCONTINUITY_REASON_REMOVE);
    verify(mockListener)
        .onMediaItemTransition(null, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED);
    verify(mockListener).onMediaMetadataChanged(MediaMetadata.EMPTY);
    verify(mockListener).onPlayerStateChanged(true, Player.STATE_IDLE);
    verify(mockListener).onPlaybackStateChanged(Player.STATE_IDLE);
    verify(mockListener)
        .onAvailableCommandsChanged(createWithDefaultCommands(/* isTimelineEmpty= */ true));
    verify(mockRemoteMediaClient, never()).queueRemoveItems(any(), any());
    verify(mockRemoteMediaClient, never()).load(any(MediaLoadRequestData.class));
  }

  @Test
  public void
      clearMediaItems_whilePlaying_transitionsToStateIdleAndUpdatesAvailableCommandsImmediately() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 10);
    clearInvocations(mockListener);

    remoteCastPlayer.clearMediaItems();

    Player.Commands emptyTimelineCommands = createWithDefaultCommands(/* isTimelineEmpty= */ true);
    assertThat(remoteCastPlayer.getCurrentTimeline().isEmpty()).isTrue();
    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
    assertThat(remoteCastPlayer.getAvailableCommands()).isEqualTo(emptyTimelineCommands);
    verify(mockListener).onPlaybackStateChanged(Player.STATE_IDLE);
    verify(mockListener).onAvailableCommandsChanged(emptyTimelineCommands);
  }

  @SuppressWarnings("deprecation") // Verifies deprecated Listener.onPlayerStateChanged.
  @Test
  public void
      addMediaItems_afterClearMediaItemsOnEndedQueue_transitionsToBufferingAndLoadsNewQueue() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);
    simulateNaturalQueueEnd();
    remoteCastPlayer.clearMediaItems();
    clearInvocations(mockRemoteMediaClient, mockListener);

    remoteCastPlayer.addMediaItems(ImmutableList.of(item3));

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_BUFFERING);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentMediaItem()).isEqualTo(item3);
    verify(mockListener)
        .onTimelineChanged(
            remoteCastPlayer.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verify(mockListener)
        .onMediaItemTransition(item3, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED);
    verify(mockListener).onMediaMetadataChanged(item3.mediaMetadata);
    verify(mockListener).onPlayerStateChanged(true, Player.STATE_BUFFERING);
    verify(mockListener).onPlaybackStateChanged(Player.STATE_BUFFERING);
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    MediaLoadRequestData requestData = loadArgumentCaptor.getValue();
    assertThat(requestData.getQueueData().getItems()).hasSize(1);
    assertThat(requestData.getQueueData().getStartIndex()).isEqualTo(0);
    assertThat(requestData.getQueueData().getStartTime())
        .isEqualTo(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED);
    assertThat(requestData.getCurrentTime())
        .isEqualTo(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED);
  }

  @Test
  public void
      setPlayWhenReadyAndSetRepeatMode_afterQueueEnded_updatesLocalStateWithoutRemoteCalls() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);
    simulateNaturalQueueEnd();
    clearInvocations(mockRemoteMediaClient, mockListener);

    remoteCastPlayer.setPlayWhenReady(false);
    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ALL);

    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ALL);
    verify(mockListener)
        .onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);
    verify(mockListener).onRepeatModeChanged(Player.REPEAT_MODE_ALL);
    verify(mockRemoteMediaClient, never()).pause();
    verify(mockRemoteMediaClient, never()).queueSetRepeatMode(anyInt(), any());
  }

  @Test
  public void onStatusUpdated_afterSetPlayWhenReadyAndRepeatModeOnEndedQueue_preservesLocalState() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);
    simulateNaturalQueueEnd();
    remoteCastPlayer.setPlayWhenReady(false);
    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ALL);

    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ALL);
  }

  @Test
  public void seekTo_afterSetPlayWhenReadyAndRepeatModeOnEndedQueue_reloadsWithUpdatedState() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);
    simulateNaturalQueueEnd();
    remoteCastPlayer.setPlayWhenReady(false);
    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ALL);
    clearInvocations(mockRemoteMediaClient);

    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 0L);

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getAutoplay()).isFalse();
    assertThat(loadArgumentCaptor.getValue().getQueueData().getRepeatMode())
        .isEqualTo(MediaStatus.REPEAT_MODE_REPEAT_ALL);
  }

  @Test
  public void onSessionEnded_afterQueueEnded_preservesRetainedTimelineAndStateEnded() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item1, item2));
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L, 20_000L},
        /* positionMs= */ 15_000L,
        /* notifyStatusUpdate= */ true);
    simulateNaturalQueueEnd();
    clearInvocations(mockListener);

    sessionManagerListener.onSessionEnding(mockCastSession);
    endCastSession(RemoteCastPlayer.SESSION_END_REASON_STOPPED);

    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_ENDED);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(20_000L);
    verify(mockListener, never()).onTimelineChanged(any(), anyInt());
    verify(mockListener, never()).onPlaybackStateChanged(anyInt());
  }

  @Test
  public void
      onSessionStarted_whenStartedByIntentToJoin_notifiesAvailableWithStartedByIntentToJoinTrue() {
    remoteCastPlayer.setSessionAvailabilityListener(mockSessionAvailabilityListener);
    when(mockCastSession.startedByIntentToJoin()).thenReturn(true);

    startCastSession();
    shadowOf(Looper.getMainLooper()).idle();

    verify(mockSessionAvailabilityListener)
        .onCastSessionAvailable(/* startedByIntentToJoin= */ true);
  }

  @Test
  public void
      onSessionStarted_whenNotStartedByIntentToJoin_notifiesAvailableWithStartedByIntentToJoinFalse() {
    remoteCastPlayer.setSessionAvailabilityListener(mockSessionAvailabilityListener);
    when(mockCastSession.startedByIntentToJoin()).thenReturn(false);

    startCastSession();
    shadowOf(Looper.getMainLooper()).idle();

    verify(mockSessionAvailabilityListener)
        .onCastSessionAvailable(/* startedByIntentToJoin= */ false);
  }

  @Test
  @SuppressWarnings("deprecation") // Testing deprecated listener method.
  public void onSessionStarted_withLegacyListener_notifiesAvailable() {
    class LegacyListener implements SessionAvailabilityListener {
      boolean onCastSessionAvailableCalled = false;

      @Override
      public void onCastSessionAvailable() {
        onCastSessionAvailableCalled = true;
      }
    }
    LegacyListener legacyListener = new LegacyListener();
    remoteCastPlayer.setSessionAvailabilityListener(legacyListener);

    startCastSession();
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(legacyListener.onCastSessionAvailableCalled).isTrue();
  }

  @Test
  public void getCurrentPosition_liveStreamWithSeekableRange_subtractsLiveSeekableRangeStart() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    MediaLiveSeekableRange seekableRange =
        new MediaLiveSeekableRange.Builder()
            .setStartTime(100_000L)
            .setEndTime(160_000L)
            .setIsMovingWindow(true)
            .setIsLiveDone(false)
            .build();
    when(mockMediaStatus.getLiveSeekableRange()).thenReturn(seekableRange);
    when(mockMediaStatus.isMediaCommandSupported(MediaStatus.COMMAND_SEEK)).thenReturn(true);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeStart()).thenReturn(100_000L);
    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        /* currentItemId= */ 1,
        new int[] {MediaInfo.STREAM_TYPE_LIVE},
        new long[] {C.TIME_UNSET},
        /* positionMs= */ 125_000L,
        /* notifyStatusUpdate= */ true);

    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(25_000L);

    // When stream position lags behind the sliding DVR window start, clamp to 0.
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeStart()).thenReturn(140_000L);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(0L);
  }

  @Test
  public void seekTo_sameWindowOnLiveStream_seeksWithRangeStartOffsetAndMasksWindowPosition() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    MediaLiveSeekableRange seekableRange =
        new MediaLiveSeekableRange.Builder()
            .setStartTime(100_000L)
            .setEndTime(160_000L)
            .setIsMovingWindow(true)
            .setIsLiveDone(false)
            .build();
    when(mockMediaStatus.getLiveSeekableRange()).thenReturn(seekableRange);
    when(mockMediaStatus.isMediaCommandSupported(MediaStatus.COMMAND_SEEK)).thenReturn(true);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeStart()).thenReturn(100_000L);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeEnd()).thenReturn(160_000L);
    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        /* currentItemId= */ 1,
        new int[] {MediaInfo.STREAM_TYPE_LIVE},
        new long[] {C.TIME_UNSET},
        /* positionMs= */ 140_000L,
        /* notifyStatusUpdate= */ true);
    clearInvocations(mockListener);

    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 20_000L);

    verify(mockRemoteMediaClient)
        .seek(
            new MediaSeekOptions.Builder()
                .setPosition(120_000L)
                .setIsSeekToInfinite(false)
                .build());
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(20_000L);
    Object uid = remoteCastPlayer.getCurrentTimeline().getWindow(0, new Timeline.Window()).uid;
    Player.PositionInfo oldPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid,
            /* mediaItemIndex= */ 0,
            mediaItems.get(0),
            /* periodUid= */ uid,
            /* periodIndex= */ 0,
            /* positionMs= */ 40_000L,
            /* contentPositionMs= */ 40_000L,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo newPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid,
            /* mediaItemIndex= */ 0,
            mediaItems.get(0),
            /* periodUid= */ uid,
            /* periodIndex= */ 0,
            /* positionMs= */ 20_000L,
            /* contentPositionMs= */ 20_000L,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    verify(mockListener)
        .onPositionDiscontinuity(oldPosition, newPosition, Player.DISCONTINUITY_REASON_SEEK);

    // Receiver confirms the seek at stream position 120_000L (window position 20_000L).
    remoteStreamPositionMs = 120_000L;
    for (ResultCallback<? super MediaChannelResult> callback :
        ImmutableList.copyOf(pendingResultCallbacks)) {
      pendingResultCallbacks.remove(callback);
      callback.onResult(defaultSuccessResult);
    }

    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(20_000L);
  }

  @Test
  public void seekToDefaultPosition_onSeekableLiveStream_seeksToLiveEdge() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    MediaLiveSeekableRange seekableRange =
        new MediaLiveSeekableRange.Builder()
            .setStartTime(100_000L)
            .setEndTime(160_000L)
            .setIsMovingWindow(true)
            .setIsLiveDone(false)
            .build();
    when(mockMediaStatus.getLiveSeekableRange()).thenReturn(seekableRange);
    when(mockMediaStatus.isMediaCommandSupported(MediaStatus.COMMAND_SEEK)).thenReturn(true);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeStart()).thenReturn(100_000L);
    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        /* currentItemId= */ 1,
        new int[] {MediaInfo.STREAM_TYPE_LIVE},
        new long[] {C.TIME_UNSET},
        /* positionMs= */ 120_000L,
        /* notifyStatusUpdate= */ true);
    Object uid = remoteCastPlayer.getCurrentTimeline().getWindow(0, new Timeline.Window()).uid;
    clearInvocations(mockListener);

    remoteCastPlayer.seekToDefaultPosition();

    verify(mockRemoteMediaClient)
        .seek(
            new MediaSeekOptions.Builder().setPosition(160_000L).setIsSeekToInfinite(true).build());
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(60_000L);
    Player.PositionInfo oldPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid,
            /* mediaItemIndex= */ 0,
            mediaItems.get(0),
            /* periodUid= */ uid,
            /* periodIndex= */ 0,
            /* positionMs= */ 20_000L,
            /* contentPositionMs= */ 20_000L,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo newPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid,
            /* mediaItemIndex= */ 0,
            mediaItems.get(0),
            /* periodUid= */ uid,
            /* periodIndex= */ 0,
            /* positionMs= */ 60_000L,
            /* contentPositionMs= */ 60_000L,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    verify(mockListener)
        .onPositionDiscontinuity(oldPosition, newPosition, Player.DISCONTINUITY_REASON_SEEK);
    verify(mockListener, never()).onMediaItemTransition(any(), anyInt());
  }

  @Test
  public void seekToNext_toAnotherWindow_passesPlayPositionUnassignedAndMasksDefaultPosition() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1, 2};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
    Timeline timeline = remoteCastPlayer.getCurrentTimeline();
    Object uid0 = timeline.getWindow(0, new Timeline.Window()).uid;
    Object uid1 = timeline.getWindow(1, new Timeline.Window()).uid;
    clearInvocations(mockListener);

    remoteCastPlayer.seekToNext();

    verify(mockRemoteMediaClient)
        .queueJumpToItem(
            /* itemId= */ 2,
            /* playPosition= */ MediaLoadRequestData.PLAY_POSITION_UNASSIGNED,
            /* customData= */ null);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(0L);
    Player.PositionInfo oldPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid0,
            /* mediaItemIndex= */ 0,
            mediaItems.get(0),
            /* periodUid= */ uid0,
            /* periodIndex= */ 0,
            /* positionMs= */ 0L,
            /* contentPositionMs= */ 0L,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    Player.PositionInfo newPosition =
        new Player.PositionInfo(
            /* windowUid= */ uid1,
            /* mediaItemIndex= */ 1,
            mediaItems.get(1),
            /* periodUid= */ uid1,
            /* periodIndex= */ 1,
            /* positionMs= */ 0L,
            /* contentPositionMs= */ 0L,
            /* adGroupIndex= */ C.INDEX_UNSET,
            /* adIndexInAdGroup= */ C.INDEX_UNSET);
    verify(mockListener)
        .onPositionDiscontinuity(oldPosition, newPosition, Player.DISCONTINUITY_REASON_SEEK);
    verify(mockListener)
        .onMediaItemTransition(mediaItems.get(1), Player.MEDIA_ITEM_TRANSITION_REASON_SEEK);
  }

  @Test
  public void onStatusUpdated_afterSeekToNextToLiveStream_unmasksToLiveEdgePosition() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1, 2};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
    remoteCastPlayer.seekToNext();
    MediaLiveSeekableRange seekableRange =
        new MediaLiveSeekableRange.Builder()
            .setStartTime(100_000L)
            .setEndTime(160_000L)
            .setIsMovingWindow(true)
            .setIsLiveDone(false)
            .build();
    when(mockMediaStatus.getLiveSeekableRange()).thenReturn(seekableRange);
    when(mockMediaStatus.isMediaCommandSupported(MediaStatus.COMMAND_SEEK)).thenReturn(true);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeStart()).thenReturn(100_000L);

    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        /* currentItemId= */ 2,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_LIVE},
        new long[] {0L, C.TIME_UNSET},
        /* positionMs= */ 160_000L,
        /* notifyStatusUpdate= */ true);

    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(60_000L);
    assertThat(remoteCastPlayer.getDuration()).isEqualTo(60_000L);
  }

  @Test
  public void setMediaItems_withDefaultPosition_passesPlayPositionUnassignedAndMasksZero() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1, 2};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);

    remoteCastPlayer.setMediaItems(mediaItems);

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    MediaLoadRequestData requestData = loadArgumentCaptor.getValue();
    assertThat(requestData.getQueueData().getStartIndex()).isEqualTo(0);
    assertThat(requestData.getQueueData().getStartTime())
        .isEqualTo(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED);
    assertThat(requestData.getCurrentTime())
        .isEqualTo(MediaLoadRequestData.PLAY_POSITION_UNASSIGNED);
    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(0L);
    verify(mockListener)
        .onTimelineChanged(
            remoteCastPlayer.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED);
    verify(mockListener)
        .onMediaItemTransition(
            mediaItems.get(0), Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED);
  }

  @Test
  public void onSessionEnded_liveStreamAfterProgressUpdate_retainsWindowRelativePosition() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    MediaLiveSeekableRange seekableRange =
        new MediaLiveSeekableRange.Builder()
            .setStartTime(100_000L)
            .setEndTime(160_000L)
            .setIsMovingWindow(true)
            .setIsLiveDone(false)
            .build();
    when(mockMediaStatus.getLiveSeekableRange()).thenReturn(seekableRange);
    when(mockMediaStatus.isMediaCommandSupported(MediaStatus.COMMAND_SEEK)).thenReturn(true);
    when(mockRemoteMediaClient.getApproximateLiveSeekableRangeStart()).thenReturn(100_000L);
    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        /* currentItemId= */ 1,
        new int[] {MediaInfo.STREAM_TYPE_LIVE},
        new long[] {C.TIME_UNSET},
        /* positionMs= */ 135_000L,
        /* notifyStatusUpdate= */ true);
    progressListener.onProgressUpdated(/* progressMs= */ 135_000L, /* durationMs= */ 0L);

    sessionManagerListener.onSessionEnding(mockCastSession);
    endCastSession(RemoteCastPlayer.SESSION_END_REASON_STOPPED);

    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(35_000L);
  }

  @Test
  public void
      getAvailableCommands_liveStreamWithSeekableRangeAndSeekCommand_updatesSeekAvailability() {
    startCastSession();
    int[] mediaQueueItemIds = new int[] {1};
    List<MediaItem> mediaItems = createMediaItems(mediaQueueItemIds);
    MediaLiveSeekableRange seekableRange =
        new MediaLiveSeekableRange.Builder()
            .setStartTime(100_000L)
            .setEndTime(160_000L)
            .setIsMovingWindow(true)
            .setIsLiveDone(false)
            .build();
    when(mockMediaStatus.getLiveSeekableRange()).thenReturn(seekableRange);
    when(mockMediaStatus.isMediaCommandSupported(MediaStatus.COMMAND_SEEK)).thenReturn(true);
    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        /* currentItemId= */ 1,
        new int[] {MediaInfo.STREAM_TYPE_LIVE},
        new long[] {C.TIME_UNSET},
        /* positionMs= */ 135_000L,
        /* notifyStatusUpdate= */ true);

    assertThat(remoteCastPlayer.isCurrentMediaItemSeekable()).isTrue();
    assertThat(remoteCastPlayer.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        .isTrue();

    when(mockMediaStatus.isMediaCommandSupported(MediaStatus.COMMAND_SEEK)).thenReturn(false);
    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.isCurrentMediaItemSeekable()).isFalse();
    assertThat(remoteCastPlayer.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        .isFalse();
  }

  @Test
  public void onStatusUpdated_timelineClearedWhileReceiverReportsPlaying_staysIdle() {
    startCastSession();
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    updateTimeLine(
        ImmutableList.of(item), /* mediaQueueItemIds= */ new int[] {10}, /* currentItemId= */ 10);
    assertThat(remoteCastPlayer.isPlaying()).isTrue();
    reset(mockListener);

    // Another sender clears the queue while the Cast SDK still reports PLAYER_STATE_PLAYING.
    updateTimeLine(
        ImmutableList.of(),
        /* mediaQueueItemIds= */ new int[0],
        /* currentItemId= */ MediaQueueItem.INVALID_ITEM_ID);

    assertThat(remoteCastPlayer.getCurrentTimeline().isEmpty()).isTrue();
    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
    assertThat(remoteCastPlayer.isPlaying()).isFalse();
    verify(mockListener).onPlaybackStateChanged(Player.STATE_IDLE);
    verify(mockListener).onIsPlayingChanged(false);
    verify(mockListener, never()).onPlaybackStateChanged(Player.STATE_READY);
    verify(mockListener, never()).onIsPlayingChanged(true);
  }

  @Test
  public void mediaQueueChanged_emptyToNonEmptyWhilePaused_updatesPlaybackState() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PAUSED);
    when(mockRemoteMediaClient.isPaused()).thenReturn(true);
    remoteMediaClientCallback.onStatusUpdated();
    assertThat(remoteCastPlayer.getCurrentTimeline().isEmpty()).isTrue();
    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
    reset(mockListener);

    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);
    updateTimeLine(
        ImmutableList.of(item),
        /* mediaQueueItemIds= */ new int[] {10},
        /* currentItemId= */ 10,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L},
        /* positionMs= */ 0L,
        /* notifyStatusUpdate= */ false);
    mediaQueueCallback.mediaQueueChanged();

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_READY);
    verify(mockListener)
        .onTimelineChanged(
            remoteCastPlayer.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
    verify(mockListener).onPlaybackStateChanged(Player.STATE_READY);
  }

  @Test
  public void onQueueStatusUpdated_emptyToNonEmptyWhilePaused_updatesPlaybackState() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PAUSED);
    when(mockRemoteMediaClient.isPaused()).thenReturn(true);
    remoteMediaClientCallback.onStatusUpdated();
    assertThat(remoteCastPlayer.getCurrentTimeline().isEmpty()).isTrue();
    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
    reset(mockListener);

    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);
    updateTimeLine(
        ImmutableList.of(item),
        /* mediaQueueItemIds= */ new int[] {10},
        /* currentItemId= */ 10,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L},
        /* positionMs= */ 0L,
        /* notifyStatusUpdate= */ false);
    remoteMediaClientCallback.onQueueStatusUpdated();

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_READY);
    verify(mockListener)
        .onTimelineChanged(
            remoteCastPlayer.getCurrentTimeline(), Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE);
    verify(mockListener).onPlaybackStateChanged(Player.STATE_READY);
  }

  @Test
  public void seekTo_completesWhileLoading_preservesMaskedPositionUntilLoadingEnds() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 10);

    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 5000);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_LOADING);
    when(mockRemoteMediaClient.getApproximateStreamPosition()).thenReturn(0L);
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);

    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(5000L);

    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_BUFFERING);
    when(mockRemoteMediaClient.getApproximateStreamPosition()).thenReturn(5200L);
    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(5200L);
  }

  @Test
  public void onStatusUpdated_externalItemSwitchWhileLoading_unmasksPosition() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 10);
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 5000);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_LOADING);
    when(mockRemoteMediaClient.getApproximateStreamPosition()).thenReturn(0L);
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(5000L);

    // Another sender switches back to item 1 while the receiver is still in PLAYER_STATE_LOADING.
    when(mockRemoteMediaClient.getApproximateStreamPosition()).thenReturn(1000L);
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {10, 20},
        /* currentItemId= */ 10);

    assertThat(remoteCastPlayer.getCurrentMediaItemIndex()).isEqualTo(0);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(1000L);
  }

  @Test
  public void onOperationResult_droppedSeekDuringPendingFetches_defersFollowingOp() {
    startCastSession();
    MediaItem item0 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 3);
    when(mockRemoteMediaClient.load(any(MediaLoadRequestData.class))).thenReturn(mockPendingResult);

    remoteCastPlayer.setMediaItems(
        ImmutableList.of(item0, item1), /* startIndex= */ 0, /* startPositionMs= */ 0L);
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    ResultCallback<MediaChannelResult> loadCallback = setResultCallbackArgumentCaptor.getValue();
    stubPendingQueueFetchAfterLoad(
        loadArgumentCaptor.getValue(), /* confirmedItemId= */ 100, /* pendingItemId= */ 101);
    remoteMediaClientCallback.onStatusUpdated();
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 5_000L);
    remoteCastPlayer.addMediaItem(item2);

    // MediaStatus becomes transiently null when the load callback arrives while item 101 fetch is
    // still pending: the same-window seek is dropped, but addMediaItem (requiresCompleteTimeline)
    // must wait for pending fetches instead of dispatching load() early.
    currentMediaStatus = null;
    loadCallback.onResult(defaultSuccessResult);

    verify(mockRemoteMediaClient, times(1)).load(any(MediaLoadRequestData.class));
    verify(mockRemoteMediaClient, never()).queueInsertItems(any(), anyInt(), any());
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(3);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(0L);

    // Once MediaStatus returns and the pending fetch completes, addMediaItem dispatches normally.
    currentMediaStatus = mockMediaStatus;
    MediaQueueItem confirmedItem1 =
        new MediaQueueItem.Builder(
                loadArgumentCaptor.getValue().getQueueData().getItems().get(1).getMedia())
            .setItemId(101)
            .build();
    when(mockMediaQueue.getItemAtIndex(eq(1), anyBoolean())).thenReturn(confirmedItem1);
    mediaQueueCallback.mediaQueueChanged();

    verify(mockRemoteMediaClient)
        .queueInsertItems(
            any(MediaQueueItem[].class), eq(MediaQueueItem.INVALID_ITEM_ID), eq(null));
  }

  @Test
  public void onStatusUpdated_timelineAndPlaybackStateChange_batchesSingleOnEvents() {
    startCastSession();
    shadowOf(Looper.getMainLooper()).idle();
    AtomicInteger observedPlaybackState = new AtomicInteger(-1);
    AtomicBoolean observedPlayWhenReady = new AtomicBoolean();
    AtomicInteger onEventsCount = new AtomicInteger();
    AtomicReference<Player.Events> receivedEvents = new AtomicReference<>();
    remoteCastPlayer.addListener(
        new Listener() {
          @Override
          public void onTimelineChanged(Timeline timeline, int reason) {
            observedPlaybackState.set(remoteCastPlayer.getPlaybackState());
            observedPlayWhenReady.set(remoteCastPlayer.getPlayWhenReady());
          }

          @Override
          public void onEvents(Player player, Player.Events events) {
            onEventsCount.incrementAndGet();
            receivedEvents.set(events);
          }
        });

    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    updateTimeLine(
        ImmutableList.of(item),
        /* mediaQueueItemIds= */ new int[] {10},
        /* currentItemId= */ 10,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L},
        /* positionMs= */ 0L,
        /* notifyStatusUpdate= */ false);
    remoteMediaClientCallback.onStatusUpdated();
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(observedPlaybackState.get()).isEqualTo(Player.STATE_READY);
    assertThat(observedPlayWhenReady.get()).isTrue();
    assertThat(onEventsCount.get()).isEqualTo(1);
    assertThat(receivedEvents.get().contains(Player.EVENT_TIMELINE_CHANGED)).isTrue();
    assertThat(receivedEvents.get().contains(Player.EVENT_PLAYBACK_STATE_CHANGED)).isTrue();
    assertThat(receivedEvents.get().contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)).isTrue();
    assertThat(receivedEvents.get().contains(Player.EVENT_IS_PLAYING_CHANGED)).isTrue();
  }

  @Test
  public void onStatusUpdated_newPlaylistLoadedFromEnded_reportsNewPositionInDiscontinuity() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    updateTimeLine(
        ImmutableList.of(item1),
        /* mediaQueueItemIds= */ new int[] {10},
        /* currentItemId= */ 10,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {10_000L},
        /* positionMs= */ 5_000L,
        /* notifyStatusUpdate= */ true);
    simulateNaturalQueueEnd();
    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_ENDED);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(10_000L);
    reset(mockListener);

    // Another sender loads a new 30s playlist at position 0 while exiting STATE_ENDED.
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    updateTimeLine(
        ImmutableList.of(item2),
        /* mediaQueueItemIds= */ new int[] {20},
        /* currentItemId= */ 20,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED},
        /* durationsMs= */ new long[] {30_000L},
        /* positionMs= */ 0L,
        /* notifyStatusUpdate= */ true);

    ArgumentCaptor<Player.PositionInfo> oldPositionCaptor =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    ArgumentCaptor<Player.PositionInfo> newPositionCaptor =
        ArgumentCaptor.forClass(Player.PositionInfo.class);
    verify(mockListener)
        .onPositionDiscontinuity(
            oldPositionCaptor.capture(),
            newPositionCaptor.capture(),
            eq(DISCONTINUITY_REASON_REMOVE));
    assertThat(oldPositionCaptor.getValue().positionMs).isEqualTo(10_000L);
    assertThat(newPositionCaptor.getValue().positionMs).isEqualTo(0L);
  }

  @SuppressWarnings("deprecation") // Verifies deprecated Listener.onPlayerStateChanged.
  @Test
  public void onStatusUpdated_timelineClearedAndPausedSimultaneously_notifiesPlayerStateOnce() {
    startCastSession();
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    updateTimeLine(
        ImmutableList.of(item), /* mediaQueueItemIds= */ new int[] {10}, /* currentItemId= */ 10);
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_READY);
    reset(mockListener);

    // Receiver clears the queue and transitions to paused in the same status update.
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PAUSED);
    when(mockRemoteMediaClient.isPaused()).thenReturn(true);
    updateTimeLine(
        ImmutableList.of(),
        /* mediaQueueItemIds= */ new int[0],
        /* currentItemId= */ MediaQueueItem.INVALID_ITEM_ID);

    assertThat(remoteCastPlayer.getCurrentTimeline().isEmpty()).isTrue();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
    verify(mockListener).onPlayerStateChanged(/* playWhenReady= */ false, Player.STATE_IDLE);
    verify(mockListener, never())
        .onPlayerStateChanged(/* playWhenReady= */ true, Player.STATE_IDLE);
    verify(mockListener).onPlaybackStateChanged(Player.STATE_IDLE);
    verify(mockListener)
        .onPlayWhenReadyChanged(
            /* playWhenReady= */ false, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE);
  }

  @Test
  public void seekTo_failsAfterLoadCommittedWhileLoading_unmasksOnlyAfterLoadingEnds() {
    startCastSession();
    MediaItem item0 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockRemoteMediaClient.load(any(MediaLoadRequestData.class))).thenReturn(mockPendingResult);

    // Load commits while receiver is PLAYER_STATE_LOADING, keeping startPositionMs (5000ms) masked.
    remoteCastPlayer.setMediaItems(
        ImmutableList.of(item0, item1), /* startIndex= */ 0, /* startPositionMs= */ 5_000L);
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 12_000L);
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    ResultCallback<MediaChannelResult> loadCallback = setResultCallbackArgumentCaptor.getValue();
    stubPendingQueueFetchAfterLoad(
        loadArgumentCaptor.getValue(), /* confirmedItemId= */ 100, /* pendingItemId= */ 101);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_LOADING);
    when(mockRemoteMediaClient.getApproximateStreamPosition()).thenReturn(0L);
    loadCallback.onResult(defaultSuccessResult);

    // Failure of the follow-up seek while still LOADING keeps the committed load's masked position.
    ResultCallback<? super MediaChannelResult> seekCallback1 =
        pendingResultCallbacks.get(pendingResultCallbacks.size() - 1);
    MediaChannelResult errorResult = mock(MediaChannelResult.class);
    when(errorResult.getStatus()).thenReturn(new Status(CastStatusCodes.FAILED));
    seekCallback1.onResult(errorResult);

    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(5_000L);

    // A second seek fails after the receiver exits LOADING: rollback unmasks baseSnapshot position.
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 15_000L);
    ResultCallback<? super MediaChannelResult> seekCallback2 =
        pendingResultCallbacks.get(pendingResultCallbacks.size() - 1);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.getApproximateStreamPosition()).thenReturn(6_200L);
    seekCallback2.onResult(errorResult);

    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(6_200L);
  }

  @Test
  public void onOperationResult_replacedWhilePendingFetches_doesNotCommitToBaseSnapshot() {
    startCastSession();
    MediaItem oldItem = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item0 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 3);
    updateTimeLine(
        ImmutableList.of(oldItem),
        /* mediaQueueItemIds= */ new int[] {10},
        /* currentItemId= */ 10);
    MediaItem initialMediaItem = remoteCastPlayer.getCurrentMediaItem();
    when(mockRemoteMediaClient.load(any(MediaLoadRequestData.class))).thenReturn(mockPendingResult);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_LOADING);
    remoteStreamPositionMs = 2_000L;

    remoteCastPlayer.setMediaItems(
        ImmutableList.of(item0, item1), /* startIndex= */ 0, /* startPositionMs= */ 5_000L);
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    ResultCallback<MediaChannelResult> loadCallback = setResultCallbackArgumentCaptor.getValue();
    stubPendingQueueFetchAfterLoad(
        loadArgumentCaptor.getValue(), /* confirmedItemId= */ 100, /* pendingItemId= */ 101);
    MediaChannelResult replacedResult = mock(MediaChannelResult.class);
    when(replacedResult.getStatus()).thenReturn(new Status(CastStatusCodes.REPLACED));
    loadCallback.onResult(replacedResult);

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentMediaItem()).isEqualTo(initialMediaItem);
    assertThat(remoteCastPlayer.getCurrentPosition()).isEqualTo(2_000L);
  }

  // Verifies androidx/media#3557: play() right after setMediaItems() on an active paused receiver
  // waits for load() to complete instead of targeting the previous media session.
  @Test
  public void setMediaItems_followedByPlay_dispatchesPlayAfterLoadCompletes() {
    MediaItem oldItem = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem newItem = createMediaItem(/* mediaQueueItemId= */ 2);
    startSessionWithQueue(
        /* playing= */ false,
        ImmutableList.of(oldItem),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);

    remoteCastPlayer.setMediaItems(ImmutableList.of(newItem));
    remoteCastPlayer.play();

    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getAutoplay()).isFalse();
    verify(mockRemoteMediaClient, never()).play();

    // Receiver finishes load() in PAUSED state; queued play() must now dispatch to the new session.
    updateTimeLine(
        ImmutableList.of(newItem),
        /* mediaQueueItemIds= */ new int[] {20},
        /* currentItemId= */ 20);

    verify(mockRemoteMediaClient).play();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
  }

  @Test
  public void setMediaItems_playWhenLoadCompletesInLoadingState_dispatchesPlay() {
    startCastSession();
    MediaItem newItem = createMediaItem(/* mediaQueueItemId= */ 1);

    remoteCastPlayer.setMediaItems(ImmutableList.of(newItem));
    remoteCastPlayer.play();
    ResultCallback<? super MediaChannelResult> loadCallback = popLastPendingCallback();
    // In PLAYER_STATE_LOADING, receiver playWhenReady is ignored even if load completed.
    currentMediaStatus = mockMediaStatus;
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_LOADING);
    loadCallback.onResult(defaultSuccessResult);

    verify(mockRemoteMediaClient).play();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
  }

  @Test
  public void addMediaItems_emptyQueueFollowedByPlay_dispatchesPlayAfterLoadCompletes() {
    startCastSession();
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);

    remoteCastPlayer.addMediaItems(ImmutableList.of(item));
    remoteCastPlayer.play();

    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
    verify(mockRemoteMediaClient).load(any(MediaLoadRequestData.class));
    verify(mockRemoteMediaClient, never()).play();

    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PAUSED);
    when(mockRemoteMediaClient.isPaused()).thenReturn(true);
    updateTimeLine(
        ImmutableList.of(item), /* mediaQueueItemIds= */ new int[] {10}, /* currentItemId= */ 10);

    verify(mockRemoteMediaClient).play();
  }

  @Test
  public void seekTo_endedQueueReloadStatusUpdateBeforeCallback_dispatchesPlayAfterCallback() {
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    startSessionWithQueue(
        /* playing= */ false,
        ImmutableList.of(item1, item2),
        /* itemIds= */ new int[] {10, 20},
        /* currentItemId= */ 20);
    simulateNaturalQueueEnd();
    remoteCastPlayer.setPlayWhenReady(false);
    clearInvocations(mockRemoteMediaClient);

    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 0, /* positionMs= */ 0L);
    ResultCallback<? super MediaChannelResult> loadCallback = popLastPendingCallback();
    remoteCastPlayer.play();

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getAutoplay()).isFalse();
    verify(mockRemoteMediaClient, never()).play();

    // Matches GMS MediaControlChannel ordering: MediaStatus updates and onStatusUpdated() fires
    // before load()'s ResultCallback runs.
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PAUSED);
    when(mockRemoteMediaClient.isPaused()).thenReturn(true);
    updateTimeLine(
        ImmutableList.of(item1, item2),
        /* mediaQueueItemIds= */ new int[] {100, 200},
        /* currentItemId= */ 100,
        new int[] {MediaInfo.STREAM_TYPE_BUFFERED, MediaInfo.STREAM_TYPE_BUFFERED},
        new long[] {0L, 0L},
        /* positionMs= */ C.TIME_UNSET,
        /* notifyStatusUpdate= */ false);
    remoteMediaClientCallback.onStatusUpdated();

    verify(mockRemoteMediaClient, never()).play();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();

    loadCallback.onResult(defaultSuccessResult);

    verify(mockRemoteMediaClient).play();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
  }

  @Test
  public void setMediaItems_pendingQueueFetchesFollowedByPlay_dispatchesPlayImmediately() {
    startCastSession();
    MediaItem item0 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 2);

    remoteCastPlayer.setMediaItems(ImmutableList.of(item0, item1));
    remoteCastPlayer.play();
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    ResultCallback<? super MediaChannelResult> loadCallback = popLastPendingCallback();
    stubPendingQueueFetchAfterLoad(
        loadArgumentCaptor.getValue(), /* confirmedItemId= */ 100, /* pendingItemId= */ 101);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PAUSED);
    when(mockRemoteMediaClient.isPaused()).thenReturn(true);
    loadCallback.onResult(defaultSuccessResult);

    // Even while item 101 is still pending in MediaQueue, play() dispatches immediately and the
    // masked 2-item timeline is preserved.
    verify(mockRemoteMediaClient).play();
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
  }

  @Test
  public void addMediaItems_followedByMoveAndPause_masksImmediatelyAndDispatchesInOrder() {
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    MediaItem item3 = createMediaItem(/* mediaQueueItemId= */ 3);
    startSessionWithQueue(
        /* playing= */ true,
        ImmutableList.of(item1, item2),
        /* itemIds= */ new int[] {10, 20},
        /* currentItemId= */ 10);

    remoteCastPlayer.addMediaItems(ImmutableList.of(item3));
    remoteCastPlayer.moveMediaItem(/* currentIndex= */ 2, /* newIndex= */ 1);
    remoteCastPlayer.pause();

    // Pause masks playWhenReady immediately while waiting in FIFO order behind add and move.
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
    verify(mockRemoteMediaClient).queueInsertItems(any(MediaQueueItem[].class), anyInt(), any());
    verify(mockRemoteMediaClient, never()).queueReorderItems(any(int[].class), anyInt(), any());
    verify(mockRemoteMediaClient, never()).pause();

    updateTimeLine(
        ImmutableList.of(item1, item2, item3),
        /* mediaQueueItemIds= */ new int[] {10, 20, 30},
        /* currentItemId= */ 10);

    verify(mockRemoteMediaClient).queueReorderItems(eq(new int[] {30}), eq(20), eq(null));
    verify(mockRemoteMediaClient, never()).pause();

    updateTimeLine(
        ImmutableList.of(item1, item3, item2),
        /* mediaQueueItemIds= */ new int[] {10, 30, 20},
        /* currentItemId= */ 10);

    verify(mockRemoteMediaClient).pause();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
  }

  @Test
  public void setMediaItems_playThenPause_coalescesToPauseOnly() {
    startCastSession();
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);

    remoteCastPlayer.setMediaItems(ImmutableList.of(item));
    remoteCastPlayer.play();
    remoteCastPlayer.pause();
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PAUSED);
    when(mockRemoteMediaClient.isPaused()).thenReturn(true);
    updateTimeLine(
        ImmutableList.of(item), /* mediaQueueItemIds= */ new int[] {10}, /* currentItemId= */ 10);

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getAutoplay()).isFalse();
    verify(mockRemoteMediaClient, never()).play();
    verify(mockRemoteMediaClient).pause();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
  }

  @Test
  public void play_followedBySetMediaItems_loadsWithAutoplayTrueAndIgnoresStalePlay() {
    MediaItem oldItem = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem newItem = createMediaItem(/* mediaQueueItemId= */ 2);
    startSessionWithQueue(
        /* playing= */ false,
        ImmutableList.of(oldItem),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);

    remoteCastPlayer.play();
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    ResultCallback<MediaChannelResult> stalePlayCallback =
        setResultCallbackArgumentCaptor.getValue();
    remoteCastPlayer.setMediaItems(ImmutableList.of(newItem));
    clearInvocations(mockListener);
    // Stale play() callback and old-session paused status update arrive while load(autoplay=true)
    // is still in flight; playWhenReady must remain true across both and through LOADING
    // completion.
    stalePlayCallback.onResult(defaultSuccessResult);
    remoteMediaClientCallback.onStatusUpdated();
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_LOADING);
    popLastPendingCallback().onResult(defaultSuccessResult);

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getAutoplay()).isTrue();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
    verify(mockListener, never()).onPlayWhenReadyChanged(anyBoolean(), anyInt());
  }

  @Test
  public void setMediaItems_playThenSetMediaItems_loadsSecondWithAutoplayTrue() {
    startCastSession();
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);

    remoteCastPlayer.setMediaItems(ImmutableList.of(item1));
    remoteCastPlayer.play();
    remoteCastPlayer.setMediaItems(ImmutableList.of(item2));

    verify(mockRemoteMediaClient, times(2)).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getAllValues().get(0).getAutoplay()).isFalse();
    assertThat(loadArgumentCaptor.getAllValues().get(1).getAutoplay()).isTrue();
    verify(mockRemoteMediaClient, never()).play();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();

    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    updateTimeLine(
        ImmutableList.of(item2), /* mediaQueueItemIds= */ new int[] {20}, /* currentItemId= */ 20);

    verify(mockRemoteMediaClient, never()).play();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
  }

  @Test
  public void setMediaItems_playWhenLoadFails_revertsPlayWhenReadyWithoutPlay() {
    startCastSession();
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);

    remoteCastPlayer.setMediaItems(ImmutableList.of(item));
    remoteCastPlayer.play();
    popLastPendingCallback().onResult(new FakeMediaChannelResult(CastStatusCodes.FAILED));

    verify(mockRemoteMediaClient, never()).play();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
    assertThat(remoteCastPlayer.getCurrentTimeline().isEmpty()).isTrue();
  }

  @Test
  public void setMediaItems_playWhenLoadReplaced_dropsQueuedPlay() {
    startCastSession();
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);

    remoteCastPlayer.setMediaItems(ImmutableList.of(item));
    remoteCastPlayer.play();
    popLastPendingCallback().onResult(new FakeMediaChannelResult(CastStatusCodes.REPLACED));

    verify(mockRemoteMediaClient, never()).play();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
  }

  @Test
  public void addMediaItems_failsWithQueuedPause_clearsPendingAndRevertsPlayWhenReady() {
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    startSessionWithQueue(
        /* playing= */ true,
        ImmutableList.of(item1),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);

    remoteCastPlayer.addMediaItems(ImmutableList.of(item2));
    ResultCallback<? super MediaChannelResult> addCallback = popLastPendingCallback();
    remoteCastPlayer.pause();
    addCallback.onResult(new FakeMediaChannelResult(CastStatusCodes.FAILED));

    // Queue failure clears pending operations (including queued pause) back to receiver state.
    verify(mockRemoteMediaClient, never()).pause();
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
  }

  @Test
  public void play_failsWithQueuedAdd_preservesQueuedAdd() {
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    startSessionWithQueue(
        /* playing= */ false,
        ImmutableList.of(item1),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);

    remoteCastPlayer.play();
    remoteCastPlayer.addMediaItems(ImmutableList.of(item2));
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    setResultCallbackArgumentCaptor
        .getValue()
        .onResult(new FakeMediaChannelResult(CastStatusCodes.FAILED));

    // Failed play() reverts playWhenReady without dropping or blocking the queued addMediaItems().
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    verify(mockRemoteMediaClient)
        .queueInsertItems(
            any(MediaQueueItem[].class), eq(MediaQueueItem.INVALID_ITEM_ID), eq(null));
  }

  @Test
  public void onStatusUpdated_pendingQueueFetchesAndInFlightPlay_adoptsPartialTimeline() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    MediaItem item0 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaQueueItem queueItem0 = createMediaQueueItem(item0, /* itemId= */ 100);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PAUSED);
    when(mockRemoteMediaClient.isPaused()).thenReturn(true);
    when(mockMediaQueue.getItemIds()).thenReturn(new int[] {100, 101});
    when(mockMediaStatus.getCurrentItemId()).thenReturn(100);
    when(mockMediaStatus.getMediaInfo()).thenReturn(queueItem0.getMedia());
    when(mockMediaStatus.getQueueItems()).thenReturn(ImmutableList.of(queueItem0));
    when(mockMediaQueue.getItemAtIndex(eq(0), anyBoolean())).thenReturn(queueItem0);
    when(mockMediaQueue.getItemAtIndex(eq(1), anyBoolean())).thenReturn(null);

    // Enqueue a playback-state op before the initial timeline has been populated.
    remoteCastPlayer.play();
    remoteMediaClientCallback.onStatusUpdated();

    // An in-flight state operation must not block initial partial receiver timeline adoption.
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(
            remoteCastPlayer
                .getCurrentTimeline()
                .getWindow(/* windowIndex= */ 0, new Timeline.Window())
                .mediaItem
                .localConfiguration
                .uri
                .toString())
        .isEqualTo(item0.localConfiguration.uri.toString());
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
  }

  @Test
  public void play_succeedsWhileReceiverLoading_preservesPlayWhenReadyWithoutFlicker() {
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);
    startSessionWithQueue(
        /* playing= */ false,
        ImmutableList.of(item),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);
    // Receiver transitions to PLAYER_STATE_LOADING where receiver playWhenReady is unavailable.
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_LOADING);
    remoteCastPlayer.play();
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    clearInvocations(mockListener);

    // play() succeeds while receiver is still loading: must stay true without spurious callbacks.
    setResultCallbackArgumentCaptor.getValue().onResult(defaultSuccessResult);

    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
    verify(mockListener, never()).onPlayWhenReadyChanged(anyBoolean(), anyInt());
  }

  @Test
  public void setMediaItems_pauseSeekThenPlay_preservesPauseBeforeSeek() {
    MediaItem item0 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 2);
    startSessionWithQueue(
        /* playing= */ true,
        ImmutableList.of(item0),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);

    remoteCastPlayer.setMediaItems(ImmutableList.of(item0, item1));
    remoteCastPlayer.pause();
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 5_000L);
    remoteCastPlayer.play();
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getAutoplay()).isTrue();
    ResultCallback<? super MediaChannelResult> loadCallback = popLastPendingCallback();

    // Load completes with item 1 still pending in MediaQueue so seekTo(1) waits on fetches.
    stubPendingQueueFetchAfterLoad(
        loadArgumentCaptor.getValue(), /* confirmedItemId= */ 100, /* pendingItemId= */ 101);
    loadCallback.onResult(defaultSuccessResult);

    // Pause before the seek barrier must not have been coalesced away by the trailing play().
    verify(mockRemoteMediaClient).pause();
    verify(mockRemoteMediaClient, never()).queueJumpToItem(anyInt(), anyLong(), any());
    verify(mockRemoteMediaClient, never()).play();
  }

  @Test
  public void onSessionStarted_playingToEmptySession_notifiesIsPlayingFalse() {
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);
    startSessionWithQueue(
        /* playing= */ true,
        ImmutableList.of(item),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);
    assertThat(remoteCastPlayer.isPlaying()).isTrue();
    CastSession newCastSession = mock(CastSession.class);
    RemoteMediaClient newRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaQueue newMediaQueue = mock(MediaQueue.class);
    when(newCastSession.getRemoteMediaClient()).thenReturn(newRemoteMediaClient);
    when(newRemoteMediaClient.getMediaQueue()).thenReturn(newMediaQueue);
    when(newRemoteMediaClient.getMediaStatus()).thenReturn(null);
    when(newRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_IDLE);

    sessionManagerListener.onSessionStarted(newCastSession, /* sessionId= */ "new_session");
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(remoteCastPlayer.getCurrentTimeline().isEmpty()).isTrue();
    assertThat(remoteCastPlayer.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
    assertThat(remoteCastPlayer.isPlaying()).isFalse();
    verify(mockListener).onPlaybackStateChanged(Player.STATE_IDLE);
    verify(mockListener).onIsPlayingChanged(false);
  }

  // Verifies both onPlayWhenReadyChanged(false, REMOTE) and onIsPlayingChanged(false) fire.
  @Test
  public void onSessionStarted_playingToPausedSession_notifiesPlayWhenReadyFalse() {
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    startSessionWithQueue(
        /* playing= */ true,
        ImmutableList.of(item1),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);
    assertThat(remoteCastPlayer.isPlaying()).isTrue();
    CastSession newCastSession = mock(CastSession.class);
    RemoteMediaClient newRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaQueue newMediaQueue = mock(MediaQueue.class);
    MediaStatus newMediaStatus = mock(MediaStatus.class);
    MediaQueueItem newQueueItem = createMediaQueueItem(item2, /* itemId= */ 20);
    when(newCastSession.getRemoteMediaClient()).thenReturn(newRemoteMediaClient);
    when(newRemoteMediaClient.getMediaQueue()).thenReturn(newMediaQueue);
    when(newRemoteMediaClient.getMediaStatus()).thenReturn(newMediaStatus);
    when(newRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PAUSED);
    when(newRemoteMediaClient.isPaused()).thenReturn(true);
    when(newMediaStatus.getCurrentItemId()).thenReturn(20);
    when(newMediaStatus.getMediaInfo()).thenReturn(newQueueItem.getMedia());
    when(newMediaStatus.getQueueItems()).thenReturn(ImmutableList.of(newQueueItem));
    when(newMediaQueue.getItemIds()).thenReturn(new int[] {20});

    sessionManagerListener.onSessionStarted(newCastSession, /* sessionId= */ "new_session");
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
    assertThat(remoteCastPlayer.isPlaying()).isFalse();
    verify(mockListener).onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE);
    verify(mockListener).onIsPlayingChanged(false);
  }

  // Verifies Play before Add is consumed into load() so no redundant play() runs before Pause.
  @Test
  public void removeMediaItem_lastItemPlayAddPause_consumesPlayInLoad() {
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    startSessionWithQueue(
        /* playing= */ false,
        ImmutableList.of(item1),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);

    remoteCastPlayer.removeMediaItem(/* index= */ 0);
    remoteCastPlayer.play();
    remoteCastPlayer.addMediaItems(ImmutableList.of(item2));
    remoteCastPlayer.pause();

    // Remove completes and empties the receiver: Add dispatches load(autoplay=true) and consumes
    // the preceding Play so only Pause remains queued behind the load.
    currentMediaStatus = null;
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_IDLE);
    updateTimeLine(
        ImmutableList.of(),
        /* mediaQueueItemIds= */ new int[0],
        /* currentItemId= */ MediaQueueItem.INVALID_ITEM_ID);

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getAutoplay()).isTrue();
    verify(mockRemoteMediaClient, never()).play();
    verify(mockRemoteMediaClient, never()).pause();

    // Load completes: Pause dispatches immediately without a redundant play().
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    updateTimeLine(
        ImmutableList.of(item2), /* mediaQueueItemIds= */ new int[] {20}, /* currentItemId= */ 20);

    verify(mockRemoteMediaClient, never()).play();
    verify(mockRemoteMediaClient).pause();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
  }

  @Test
  public void removeMediaItem_lastItemPlayThenAddFails_retainsPreLoadPlayWhenReady() {
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    startSessionWithQueue(
        /* playing= */ false,
        ImmutableList.of(item1),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);

    remoteCastPlayer.removeMediaItem(/* index= */ 0);
    remoteCastPlayer.play();
    remoteCastPlayer.addMediaItems(ImmutableList.of(item2));

    currentMediaStatus = null;
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_IDLE);
    updateTimeLine(
        ImmutableList.of(),
        /* mediaQueueItemIds= */ new int[0],
        /* currentItemId= */ MediaQueueItem.INVALID_ITEM_ID);
    verify(mockRemoteMediaClient).load(any(MediaLoadRequestData.class));
    popLastPendingCallback().onResult(new FakeMediaChannelResult(CastStatusCodes.FAILED));

    assertThat(remoteCastPlayer.getCurrentTimeline().isEmpty()).isTrue();
    assertThat(remoteCastPlayer.getPlayWhenReady()).isTrue();
  }

  @Test
  public void seekTo_afterPauseAndPlay_waitsForPlaybackStateOperations() {
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    startSessionWithQueue(
        /* playing= */ true,
        ImmutableList.of(item1, item2),
        /* itemIds= */ new int[] {10, 20},
        /* currentItemId= */ 10);

    remoteCastPlayer.pause();
    remoteCastPlayer.play();
    remoteCastPlayer.seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 5000);

    verify(mockRemoteMediaClient).pause();
    verify(mockRemoteMediaClient, never()).play();
    verify(mockRemoteMediaClient, never()).queueJumpToItem(anyInt(), anyLong(), any());

    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PAUSED);
    when(mockRemoteMediaClient.isPaused()).thenReturn(true);
    setResultCallbackArgumentCaptor.getValue().onResult(defaultSuccessResult);

    verify(mockRemoteMediaClient).play();
    verify(mockRemoteMediaClient, never()).queueJumpToItem(anyInt(), anyLong(), any());

    verify(mockPendingResult, times(2))
        .setResultCallback(setResultCallbackArgumentCaptor.capture());
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    setResultCallbackArgumentCaptor.getValue().onResult(defaultSuccessResult);

    verify(mockRemoteMediaClient)
        .queueJumpToItem(/* itemId= */ 20, /* playPosition= */ 5000, /* customData= */ null);
  }

  @Test
  public void pause_inFlightWhenQueueEnds_preservesPlayWhenReadyFalse() {
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);
    startSessionWithQueue(
        /* playing= */ true,
        ImmutableList.of(item),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);

    remoteCastPlayer.pause();
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    ResultCallback<MediaChannelResult> pauseCallback = setResultCallbackArgumentCaptor.getValue();
    simulateNaturalQueueEnd();
    // Stale callback from the pre-queue-end pause is ignored without reverting playWhenReady.
    pauseCallback.onResult(new FakeMediaChannelResult(CastStatusCodes.FAILED));

    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
  }

  // Verifies onStatusUpdated() flushes playWhenReady and sibling state changes in one onEvents()
  // batch with updated sibling state visible inside onPlayWhenReadyChanged().
  @Test
  public void onStatusUpdated_playWhenReadyAndSiblingChanges_batchesSingleOnEvents() {
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);
    startSessionWithQueue(
        /* playing= */ false,
        ImmutableList.of(item),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);
    AtomicInteger onEventsCount = new AtomicInteger();
    AtomicInteger onAvailableCommandsCount = new AtomicInteger();
    AtomicReference<Player.Events> receivedEvents = new AtomicReference<>();
    AtomicInteger observedRepeatMode = new AtomicInteger(-1);
    AtomicReference<PlaybackParameters> observedPlaybackParameters = new AtomicReference<>();
    AtomicBoolean observedSetVolumeAvailable = new AtomicBoolean();
    remoteCastPlayer.addListener(
        new Listener() {
          @Override
          public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
            observedRepeatMode.set(remoteCastPlayer.getRepeatMode());
            observedPlaybackParameters.set(remoteCastPlayer.getPlaybackParameters());
            observedSetVolumeAvailable.set(remoteCastPlayer.isCommandAvailable(COMMAND_SET_VOLUME));
          }

          @Override
          public void onAvailableCommandsChanged(Player.Commands availableCommands) {
            onAvailableCommandsCount.incrementAndGet();
          }

          @Override
          public void onEvents(Player player, Player.Events events) {
            onEventsCount.incrementAndGet();
            receivedEvents.set(events);
          }
        });

    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    when(mockMediaStatus.getQueueRepeatMode()).thenReturn(MediaStatus.REPEAT_MODE_REPEAT_ALL);
    when(mockMediaStatus.getPlaybackRate()).thenReturn(1.5);
    when(mockMediaStatus.isMediaCommandSupported(MediaStatus.COMMAND_SET_VOLUME)).thenReturn(true);
    remoteMediaClientCallback.onStatusUpdated();
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(onEventsCount.get()).isEqualTo(1);
    assertThat(onAvailableCommandsCount.get()).isEqualTo(1);
    assertThat(observedRepeatMode.get()).isEqualTo(Player.REPEAT_MODE_ALL);
    assertThat(observedPlaybackParameters.get()).isEqualTo(new PlaybackParameters(1.5f));
    assertThat(observedSetVolumeAvailable.get()).isTrue();
    Player.Events events = receivedEvents.get();
    assertThat(events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)).isTrue();
    assertThat(events.contains(Player.EVENT_IS_PLAYING_CHANGED)).isTrue();
    assertThat(events.contains(Player.EVENT_REPEAT_MODE_CHANGED)).isTrue();
    assertThat(events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)).isTrue();
    assertThat(events.contains(Player.EVENT_AVAILABLE_COMMANDS_CHANGED)).isTrue();
  }

  @Test
  public void onSessionEnding_inFlightPauseCallbackBeforeSessionEnded_preservesSnapshot() {
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);
    startSessionWithQueue(
        /* playing= */ true,
        ImmutableList.of(item),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);

    remoteCastPlayer.pause();
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    ResultCallback<MediaChannelResult> pauseCallback = setResultCallbackArgumentCaptor.getValue();
    // Cast session begins ending and clears MediaStatus/MediaQueue before onSessionEnded.
    sessionManagerListener.onSessionEnding(mockCastSession);
    currentMediaStatus = null;
    remoteQueueItemIds = new int[0];
    remoteQueueItems = ImmutableList.of();
    // Late pause() callback arrives before onSessionEnded; frozen snapshot must remain intact.
    pauseCallback.onResult(defaultSuccessResult);

    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
  }

  @Test
  public void setMediaItems_followedBySetRepeatMode_dispatchesAfterLoadCompletes() {
    MediaItem oldItem = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem newItem = createMediaItem(/* mediaQueueItemId= */ 2);
    startSessionWithQueue(
        /* playing= */ false,
        ImmutableList.of(oldItem),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);

    remoteCastPlayer.setMediaItems(ImmutableList.of(newItem));
    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ALL);

    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ALL);
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getQueueData().getRepeatMode())
        .isEqualTo(MediaStatus.REPEAT_MODE_REPEAT_OFF);
    verify(mockRemoteMediaClient, never()).queueSetRepeatMode(anyInt(), any());

    updateTimeLine(
        ImmutableList.of(newItem),
        /* mediaQueueItemIds= */ new int[] {20},
        /* currentItemId= */ 20);

    verify(mockRemoteMediaClient)
        .queueSetRepeatMode(MediaStatus.REPEAT_MODE_REPEAT_ALL, /* customData= */ null);
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ALL);
  }

  @Test
  public void setMediaItems_repeatModeOneThenAll_coalescesAndSendsOnlyAll() {
    startCastSession();
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);

    remoteCastPlayer.setMediaItems(ImmutableList.of(item));
    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ONE);
    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ALL);
    updateTimeLine(
        ImmutableList.of(item), /* mediaQueueItemIds= */ new int[] {10}, /* currentItemId= */ 10);

    verify(mockRemoteMediaClient, never())
        .queueSetRepeatMode(eq(MediaStatus.REPEAT_MODE_REPEAT_SINGLE), any());
    verify(mockRemoteMediaClient)
        .queueSetRepeatMode(MediaStatus.REPEAT_MODE_REPEAT_ALL, /* customData= */ null);
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ALL);
  }

  @Test
  public void setMediaItems_playRepeatModeThenPause_coalescesPlayAndDispatchesInOrder() {
    startCastSession();
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);

    remoteCastPlayer.setMediaItems(ImmutableList.of(item));
    remoteCastPlayer.play();
    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ALL);
    remoteCastPlayer.pause();
    updateTimeLine(
        ImmutableList.of(item), /* mediaQueueItemIds= */ new int[] {10}, /* currentItemId= */ 10);

    // Repeat mode dispatches first (play was coalesced into pause behind it).
    verify(mockRemoteMediaClient, never()).play();
    verify(mockRemoteMediaClient)
        .queueSetRepeatMode(MediaStatus.REPEAT_MODE_REPEAT_ALL, /* customData= */ null);
    verify(mockRemoteMediaClient, never()).pause();

    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    when(mockMediaStatus.getQueueRepeatMode()).thenReturn(MediaStatus.REPEAT_MODE_REPEAT_ALL);
    setResultCallbackArgumentCaptor.getValue().onResult(defaultSuccessResult);

    verify(mockRemoteMediaClient).pause();
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ALL);
    assertThat(remoteCastPlayer.getPlayWhenReady()).isFalse();
  }

  @Test
  public void setRepeatMode_followedBySetMediaItems_loadsWithRepeatModeAndIgnoresStaleCallback() {
    MediaItem oldItem = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem newItem = createMediaItem(/* mediaQueueItemId= */ 2);
    startSessionWithQueue(
        /* playing= */ false,
        ImmutableList.of(oldItem),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);

    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ALL);
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    ResultCallback<MediaChannelResult> staleRepeatModeCallback =
        setResultCallbackArgumentCaptor.getValue();
    remoteCastPlayer.setMediaItems(ImmutableList.of(newItem));
    clearInvocations(mockListener);
    // Stale callback and old-session REPEAT_OFF status arrive during in-flight load and LOADING.
    staleRepeatModeCallback.onResult(defaultSuccessResult);
    remoteMediaClientCallback.onStatusUpdated();
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_LOADING);
    popLastPendingCallback().onResult(defaultSuccessResult);

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getQueueData().getRepeatMode())
        .isEqualTo(MediaStatus.REPEAT_MODE_REPEAT_ALL);
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ALL);
    verify(mockListener, never()).onRepeatModeChanged(anyInt());
  }

  @Test
  public void setRepeatMode_failsWithQueuedAdd_revertsRepeatModeAndPreservesQueuedAdd() {
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    startSessionWithQueue(
        /* playing= */ false,
        ImmutableList.of(item1),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);
    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ALL);
    remoteCastPlayer.addMediaItems(ImmutableList.of(item2));
    assertThat(remoteCastPlayer.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))
        .isTrue();
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());

    setResultCallbackArgumentCaptor
        .getValue()
        .onResult(new FakeMediaChannelResult(CastStatusCodes.FAILED));

    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_OFF);
    verify(mockListener).onRepeatModeChanged(Player.REPEAT_MODE_OFF);
    assertThat(remoteCastPlayer.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))
        .isFalse();
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    verify(mockRemoteMediaClient)
        .queueInsertItems(
            any(MediaQueueItem[].class), eq(MediaQueueItem.INVALID_ITEM_ID), eq(null));
  }

  @Test
  public void setMediaItems_failsWithQueuedRepeatMode_clearsPendingAndRevertsRepeatMode() {
    startCastSession();
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);

    remoteCastPlayer.setMediaItems(ImmutableList.of(item));
    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ALL);
    popLastPendingCallback().onResult(new FakeMediaChannelResult(CastStatusCodes.FAILED));

    verify(mockRemoteMediaClient, never()).queueSetRepeatMode(anyInt(), any());
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_OFF);
    assertThat(remoteCastPlayer.getCurrentTimeline().isEmpty()).isTrue();
  }

  @Test
  public void setMediaItems_failsWhenReceiverRepeatModeChanged_rollsBackToReceiverRepeatMode() {
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    startSessionWithQueue(
        /* playing= */ false,
        ImmutableList.of(item1),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);

    remoteCastPlayer.setMediaItems(ImmutableList.of(item2));
    when(mockMediaStatus.getQueueRepeatMode()).thenReturn(MediaStatus.REPEAT_MODE_REPEAT_ALL);
    popLastPendingCallback().onResult(new FakeMediaChannelResult(CastStatusCodes.FAILED));

    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ALL);
    verify(mockListener).onRepeatModeChanged(Player.REPEAT_MODE_ALL);
    assertThat(remoteCastPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);
    assertThat(remoteCastPlayer.getCurrentMediaItem().localConfiguration.uri)
        .isEqualTo(item1.localConfiguration.uri);
  }

  @Test
  public void setRepeatMode_succeedsWhileReceiverLoading_preservesUntilLoadingEnds() {
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);
    startSessionWithQueue(
        /* playing= */ false,
        ImmutableList.of(item),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);
    // Receiver transitions to PLAYER_STATE_LOADING where receiver repeatMode defaults to OFF.
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_LOADING);
    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ALL);
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    clearInvocations(mockListener);

    setResultCallbackArgumentCaptor.getValue().onResult(defaultSuccessResult);

    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ALL);
    verify(mockListener, never()).onRepeatModeChanged(anyInt());

    // Once PLAYER_STATE_LOADING ends, receiver-reported repeatMode updates are applied again.
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PAUSED);
    when(mockMediaStatus.getQueueRepeatMode()).thenReturn(MediaStatus.REPEAT_MODE_REPEAT_SINGLE);
    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ONE);
    verify(mockListener).onRepeatModeChanged(Player.REPEAT_MODE_ONE);
  }

  @Test
  public void onStatusUpdated_repeatAllAndShuffle_mapsToRepeatModeAll() {
    startCastSession();
    currentMediaStatus = mockMediaStatus;
    when(mockMediaStatus.getQueueRepeatMode())
        .thenReturn(MediaStatus.REPEAT_MODE_REPEAT_ALL_AND_SHUFFLE);

    remoteMediaClientCallback.onStatusUpdated();

    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ALL);
    verify(mockListener).onRepeatModeChanged(Player.REPEAT_MODE_ALL);
  }

  @Test
  public void onSessionStarted_repeatAllToRepeatOffSession_notifiesRepeatModeChanged() {
    MediaItem item1 = createMediaItem(/* mediaQueueItemId= */ 1);
    MediaItem item2 = createMediaItem(/* mediaQueueItemId= */ 2);
    when(mockMediaStatus.getQueueRepeatMode()).thenReturn(MediaStatus.REPEAT_MODE_REPEAT_ALL);
    startSessionWithQueue(
        /* playing= */ true,
        ImmutableList.of(item1),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ALL);
    CastSession newCastSession = mock(CastSession.class);
    RemoteMediaClient newRemoteMediaClient = mock(RemoteMediaClient.class);
    MediaQueue newMediaQueue = mock(MediaQueue.class);
    MediaStatus newMediaStatus = mock(MediaStatus.class);
    MediaQueueItem newQueueItem = createMediaQueueItem(item2, /* itemId= */ 20);
    when(newCastSession.getRemoteMediaClient()).thenReturn(newRemoteMediaClient);
    when(newRemoteMediaClient.getMediaQueue()).thenReturn(newMediaQueue);
    when(newRemoteMediaClient.getMediaStatus()).thenReturn(newMediaStatus);
    when(newRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(newRemoteMediaClient.isPaused()).thenReturn(false);
    when(newMediaStatus.getQueueRepeatMode()).thenReturn(MediaStatus.REPEAT_MODE_REPEAT_OFF);
    when(newMediaStatus.getCurrentItemId()).thenReturn(20);
    when(newMediaStatus.getMediaInfo()).thenReturn(newQueueItem.getMedia());
    when(newMediaStatus.getQueueItems()).thenReturn(ImmutableList.of(newQueueItem));
    when(newMediaQueue.getItemIds()).thenReturn(new int[] {20});

    sessionManagerListener.onSessionStarted(newCastSession, /* sessionId= */ "new_session");
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_OFF);
    verify(mockListener).onRepeatModeChanged(Player.REPEAT_MODE_OFF);
  }

  @Test
  public void setRepeatMode_inFlightWhenQueueEnds_preservesRepeatModeAndAppliesOnReload() {
    MediaItem item = createMediaItem(/* mediaQueueItemId= */ 1);
    startSessionWithQueue(
        /* playing= */ true,
        ImmutableList.of(item),
        /* itemIds= */ new int[] {10},
        /* currentItemId= */ 10);
    remoteCastPlayer.setRepeatMode(Player.REPEAT_MODE_ALL);
    verify(mockPendingResult).setResultCallback(setResultCallbackArgumentCaptor.capture());
    ResultCallback<MediaChannelResult> staleRepeatModeCallback =
        setResultCallbackArgumentCaptor.getValue();
    simulateNaturalQueueEnd();
    clearInvocations(mockRemoteMediaClient, mockListener);

    // Stale callback from the pre-queue-end setRepeatMode is ignored; reload uses REPEAT_ALL.
    staleRepeatModeCallback.onResult(new FakeMediaChannelResult(CastStatusCodes.FAILED));
    remoteCastPlayer.seekTo(/* positionMs= */ 0);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_LOADING);
    remoteMediaClientCallback.onStatusUpdated();
    popLastPendingCallback().onResult(defaultSuccessResult);

    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    assertThat(loadArgumentCaptor.getValue().getQueueData().getRepeatMode())
        .isEqualTo(MediaStatus.REPEAT_MODE_REPEAT_ALL);
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ALL);
    verify(mockListener, never()).onRepeatModeChanged(anyInt());
  }

  private void startSessionWithQueue(
      boolean playing, List<MediaItem> items, int[] itemIds, int currentItemId) {
    startCastSession();
    when(mockRemoteMediaClient.getPlayerState())
        .thenReturn(playing ? MediaStatus.PLAYER_STATE_PLAYING : MediaStatus.PLAYER_STATE_PAUSED);
    when(mockRemoteMediaClient.isPaused()).thenReturn(!playing);
    updateTimeLine(items, itemIds, currentItemId);
    clearInvocations(mockRemoteMediaClient, mockPendingResult, mockListener);
  }

  private ResultCallback<? super MediaChannelResult> popLastPendingCallback() {
    return pendingResultCallbacks.remove(pendingResultCallbacks.size() - 1);
  }

  private static MediaQueueItem createMediaQueueItem(MediaItem item, int itemId) {
    return new MediaQueueItem.Builder(
            new MediaInfo.Builder(item.localConfiguration.uri.toString())
                .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
                .setContentType(MimeTypes.APPLICATION_MPD)
                .build())
        .setItemId(itemId)
        .build();
  }

  private void stubPendingQueueFetchAfterLoad(
      MediaLoadRequestData loadRequest, int confirmedItemId, int pendingItemId) {
    currentMediaStatus = mockMediaStatus;
    MediaQueueItem confirmedItem =
        new MediaQueueItem.Builder(loadRequest.getQueueData().getItems().get(0).getMedia())
            .setItemId(confirmedItemId)
            .build();
    remoteQueueItemIds = new int[] {confirmedItemId, pendingItemId};
    remoteCurrentItemId = confirmedItemId;
    when(mockMediaStatus.getMediaInfo()).thenReturn(confirmedItem.getMedia());
    remoteQueueItems = ImmutableList.of(confirmedItem);
    when(mockMediaQueue.getItemAtIndex(eq(1), anyBoolean())).thenReturn(null);
  }

  private void startCastSession() {
    currentCastSession = mockCastSession;
    currentRemoteMediaClient = mockRemoteMediaClient;
    when(mockRemoteMediaClient.getMediaQueue()).thenReturn(mockMediaQueue);
    sessionManagerListener.onSessionStarted(mockCastSession, /* sessionId= */ "session_id");
    verify(mockCastSession, atLeastOnce()).addCastListener(castListenerArgumentCaptor.capture());
    castListener = castListenerArgumentCaptor.getValue();
    verify(mockRemoteMediaClient, atLeastOnce())
        .registerCallback(remoteMediaClientCallbackArgumentCaptor.capture());
    remoteMediaClientCallback = remoteMediaClientCallbackArgumentCaptor.getValue();
    verify(mockMediaQueue, atLeastOnce())
        .registerCallback(mediaQueueCallbackArgumentCaptor.capture());
    mediaQueueCallback = mediaQueueCallbackArgumentCaptor.getValue();
    verify(mockRemoteMediaClient, atLeastOnce())
        .addProgressListener(progressListenerArgumentCaptor.capture(), anyLong());
    progressListener = progressListenerArgumentCaptor.getValue();
    clearInvocations(mockListener);
  }

  private void endCastSession(int error) {
    currentCastSession = null;
    currentRemoteMediaClient = null;
    currentMediaStatus = null;
    sessionManagerListener.onSessionEnded(mockCastSession, error);
  }

  private void suspendCastSession(int reason) {
    currentCastSession = null;
    currentRemoteMediaClient = null;
    currentMediaStatus = null;
    sessionManagerListener.onSessionSuspended(mockCastSession, reason);
  }

  private void simulateNaturalQueueEnd() {
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_IDLE);
    when(mockRemoteMediaClient.getIdleReason()).thenReturn(MediaStatus.IDLE_REASON_FINISHED);
    remoteStreamPositionMs = 0;
    when(mockMediaStatus.getLoadingItemId()).thenReturn(MediaQueueItem.INVALID_ITEM_ID);
    updateTimeLine(
        ImmutableList.of(),
        /* mediaQueueItemIds= */ new int[0],
        /* currentItemId= */ MediaQueueItem.INVALID_ITEM_ID);
  }

  private int[] createMediaQueueItemIds(int numberOfIds) {
    int[] mediaQueueItemIds = new int[numberOfIds];
    for (int i = 0; i < numberOfIds; i++) {
      mediaQueueItemIds[i] = i + 1;
    }
    return mediaQueueItemIds;
  }

  private List<MediaItem> createMediaItems(int[] mediaQueueItemIds) {
    List<MediaItem> mediaItems = new ArrayList<>();
    for (int mediaQueueItemId : mediaQueueItemIds) {
      mediaItems.add(createMediaItem(mediaQueueItemId));
    }
    return mediaItems;
  }

  private MediaItem createMediaItem(int mediaQueueItemId) {
    return new MediaItem.Builder()
        .setUri("http://www.google.com/video" + mediaQueueItemId)
        .setMediaMetadata(
            new MediaMetadata.Builder().setArtist("Foo Bar - " + mediaQueueItemId).build())
        .setMimeType(MimeTypes.APPLICATION_MPD)
        .build();
  }

  private void addMediaItemsAndUpdateTimeline(List<MediaItem> mediaItems, int[] mediaQueueItemIds) {
    checkState(mediaItems.size() == mediaQueueItemIds.length);
    remoteCastPlayer.addMediaItems(mediaItems);
    updateTimeLine(mediaItems, mediaQueueItemIds, /* currentItemId= */ 1);
  }

  private void updateTimeLine(
      List<MediaItem> mediaItems, int[] mediaQueueItemIds, int currentItemId) {
    int[] streamTypes = new int[mediaItems.size()];
    Arrays.fill(streamTypes, MediaInfo.STREAM_TYPE_BUFFERED);
    long[] durationsMs = new long[mediaItems.size()];
    updateTimeLine(
        mediaItems,
        mediaQueueItemIds,
        currentItemId,
        streamTypes,
        durationsMs,
        /* positionMs= */ C.TIME_UNSET,
        /* notifyStatusUpdate= */ true);
  }

  private void updateTimeLine(
      List<MediaItem> mediaItems,
      int[] mediaQueueItemIds,
      int currentItemId,
      int[] streamTypes,
      long[] durationsMs,
      long positionMs,
      boolean notifyStatusUpdate) {
    // Set up mocks to allow the player to update the timeline.
    remoteCurrentItem = null;
    remoteQueueItemsById.clear();
    Timeline existingTimeline = remoteCastPlayer.getCurrentTimeline();
    Timeline.Window existingWindow = new Timeline.Window();
    HashSet<Object> matchedUids = new HashSet<>();
    List<MediaQueueItem> queueItems = new ArrayList<>();
    for (int i = 0; i < mediaQueueItemIds.length; i++) {
      MediaItem mediaItem = mediaItems.get(i);
      int mediaQueueItemId = mediaQueueItemIds[i];
      int streamType = streamTypes[i];
      long durationMs = durationsMs[i];
      String contentId =
          mediaItem.mediaId.equals(MediaItem.DEFAULT_MEDIA_ID)
              ? mediaItem.localConfiguration.uri.toString()
              : mediaItem.mediaId;
      MediaInfo.Builder mediaInfoBuilder =
          new MediaInfo.Builder(contentId)
              .setStreamType(streamType)
              .setContentType(mediaItem.localConfiguration.mimeType);
      if (durationMs != C.TIME_UNSET) {
        mediaInfoBuilder.setStreamDuration(durationMs);
      }
      boolean attachedCustomData = false;
      for (int s = sentQueueItems.size() - 1; s >= 0; s--) {
        MediaInfo sentMedia = sentQueueItems.get(s).getMedia();
        if (sentMedia != null
            && contentId.equals(sentMedia.getContentId())
            && sentMedia.getCustomData() != null
            && matchedUids.add(
                sentMedia.getCustomData().optString(CastTimelineTracker.KEY_SYNTHETIC_ID))) {
          mediaInfoBuilder.setCustomData(sentMedia.getCustomData());
          attachedCustomData = true;
          break;
        }
      }
      if (!attachedCustomData) {
        for (int w = 0; w < existingTimeline.getWindowCount(); w++) {
          existingTimeline.getWindow(w, existingWindow);
          if (existingWindow.mediaItem.equals(mediaItem)
              && matchedUids.add(existingWindow.uid.toString())) {
            try {
              mediaInfoBuilder.setCustomData(
                  new JSONObject()
                      .put(CastTimelineTracker.KEY_SYNTHETIC_ID, existingWindow.uid.toString()));
            } catch (JSONException e) {
              throw new IllegalStateException(e);
            }
            break;
          }
        }
      }
      MediaInfo mediaInfo = mediaInfoBuilder.build();
      MediaQueueItem mediaQueueItem = mock(MediaQueueItem.class);
      when(mediaQueueItem.getItemId()).thenReturn(mediaQueueItemId);
      when(mediaQueueItem.getMedia()).thenReturn(mediaInfo);
      remoteQueueItemsById.put(mediaQueueItemId, mediaQueueItem);
      queueItems.add(mediaQueueItem);
      if (mediaQueueItemId == currentItemId) {
        remoteCurrentItem = mediaQueueItem;
        when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
      }
    }
    if (positionMs != C.TIME_UNSET) {
      remoteStreamPositionMs = positionMs;
    }
    if (mediaQueueItemIds.length > 0) {
      currentMediaStatus = mockMediaStatus;
    }
    remoteQueueItemIds = mediaQueueItemIds;
    remoteQueueItems = queueItems;
    remoteCurrentItemId = currentItemId == C.INDEX_UNSET ? 0 : currentItemId;

    if (notifyStatusUpdate) {
      ImmutableList<ResultCallback<? super MediaChannelResult>> callbacks =
          ImmutableList.copyOf(pendingResultCallbacks);
      pendingResultCallbacks.clear();
      for (ResultCallback<? super MediaChannelResult> callback : callbacks) {
        callback.onResult(defaultSuccessResult);
      }
      // Call listener to update the timeline of the player.
      remoteMediaClientCallback.onStatusUpdated();
    }
  }

  private static Player.Commands createWithDefaultCommands(
      boolean isTimelineEmpty, @Player.Command int... additionalCommands) {
    Player.Commands.Builder builder = new Player.Commands.Builder();
    builder.addAll(RemoteCastPlayer.PERMANENT_AVAILABLE_COMMANDS);
    // The remote cast player in set up provides a track selector, making this command available by
    // default in this class.
    builder.add(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS);
    if (!isTimelineEmpty) {
      builder.add(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM);
      builder.add(COMMAND_SEEK_TO_PREVIOUS);
      builder.add(COMMAND_SEEK_BACK);
      builder.add(COMMAND_SEEK_FORWARD);
    }
    builder.addAll(additionalCommands);
    return builder.build();
  }

  private static Player.Commands createWithDefaultCommands(
      @Player.Command int... additionalCommands) {
    return createWithDefaultCommands(/* isTimelineEmpty= */ false, additionalCommands);
  }

  /** A {@link CastTrackSelector} that returns the default result for each request. */
  private static class DefaultResultCastTrackSelector extends CastTrackSelector {
    @Override
    public CastTrackSelectorResult evaluate(CastTrackSelectorRequest request) {
      return request.buildResultUpon().build();
    }
  }

  private static final class FakeMediaChannelResult implements MediaChannelResult {
    private final int statusCode;

    private FakeMediaChannelResult(int statusCode) {
      this.statusCode = statusCode;
    }

    @Override
    public Status getStatus() {
      return new Status(statusCode);
    }

    @Override
    public @Nullable JSONObject getCustomData() {
      return null;
    }

    @Override
    public @Nullable MediaError getMediaError() {
      return null;
    }
  }

  /** A {@link PendingResult} that records its callbacks in {@link #pendingResultCallbacks}. */
  private final class RecordingPendingResult extends PendingResult<MediaChannelResult> {
    @Override
    public MediaChannelResult await() {
      throw new UnsupportedOperationException();
    }

    @Override
    public MediaChannelResult await(long time, TimeUnit units) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void cancel() {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean isCanceled() {
      return false;
    }

    @Override
    public void setResultCallback(ResultCallback<? super MediaChannelResult> callback) {
      pendingResultCallbacks.add(callback);
    }

    @Override
    public void setResultCallback(
        ResultCallback<? super MediaChannelResult> callback, long time, TimeUnit units) {
      throw new UnsupportedOperationException();
    }
  }
}
