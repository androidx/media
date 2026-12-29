/*
 * Copyright 2025 The Android Open Source Project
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

import static com.google.common.truth.Truth.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.MockitoAnnotations.openMocks;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;
import androidx.media3.common.DeviceInfo;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.test.utils.FakePlayer;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.android.gms.cast.CastStatusCodes;
import com.google.android.gms.cast.MediaInfo;
import com.google.android.gms.cast.MediaLoadRequestData;
import com.google.android.gms.cast.MediaQueueData;
import com.google.android.gms.cast.MediaQueueItem;
import com.google.android.gms.cast.MediaStatus;
import com.google.android.gms.cast.framework.CastContext;
import com.google.android.gms.cast.framework.CastSession;
import com.google.android.gms.cast.framework.SessionManager;
import com.google.android.gms.cast.framework.SessionManagerListener;
import com.google.android.gms.cast.framework.media.MediaQueue;
import com.google.android.gms.cast.framework.media.RemoteMediaClient;
import com.google.android.gms.common.api.PendingResult;
import com.google.common.collect.ImmutableList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;

@RunWith(AndroidJUnit4.class)
public final class CastPlayerTest {

  private static final DeviceInfo DEVICE_INFO_LOCAL =
      new DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_LOCAL).build();

  private AutoCloseable mock;
  private CastPlayer.Builder castPlayerBuilder;
  private CastPlayer castPlayer;
  private RemoteCastPlayer remoteCastPlayer;
  private SessionManagerListener<CastSession> castSessionListener;
  private FakePlayer localPlayer;
  @Mock private RemoteMediaClient mockRemoteMediaClient;
  @Mock private PendingResult<RemoteMediaClient.MediaChannelResult> mockPendingResult;
  @Mock private MediaStatus mockMediaStatus;
  @Mock private MediaQueue mockMediaQueue;
  @Mock private CastContext mockCastContext;
  @Mock private SessionManager mockSessionManager;
  @Mock private CastSession mockCastSession;
  @Mock private Player.Listener mockListener;
  @Captor private ArgumentCaptor<SessionManagerListener<CastSession>> sessionManagerListenerCaptor;

  @Before
  public void setUp() {
    mock = openMocks(this);
    localPlayer = new FakePlayer();
    when(mockCastContext.getSessionManager()).thenReturn(mockSessionManager);
    when(mockCastSession.getRemoteMediaClient()).thenReturn(mockRemoteMediaClient);
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(mockMediaStatus);
    when(mockRemoteMediaClient.getMediaQueue()).thenReturn(mockMediaQueue);
    when(mockRemoteMediaClient.play()).thenReturn(mockPendingResult);
    when(mockRemoteMediaClient.pause()).thenReturn(mockPendingResult);
    when(mockRemoteMediaClient.queueSetRepeatMode(anyInt(), any())).thenReturn(mockPendingResult);
    when(mockRemoteMediaClient.load((MediaLoadRequestData) any())).thenReturn(mockPendingResult);
    when(mockRemoteMediaClient.setPlaybackRate(anyDouble(), any())).thenReturn(mockPendingResult);
    when(mockMediaStatus.getMediaInfo()).thenReturn(new MediaInfo.Builder("contentId").build());
    when(mockMediaQueue.getItemIds()).thenReturn(new int[0]);
    // Make the remote media client present the same default values as ExoPlayer:
    when(mockRemoteMediaClient.isPaused()).thenReturn(true);
    when(mockMediaStatus.getQueueRepeatMode()).thenReturn(MediaStatus.REPEAT_MODE_REPEAT_OFF);
    when(mockMediaStatus.getStreamVolume()).thenReturn(1.0);
    when(mockMediaStatus.getPlaybackRate()).thenReturn(1.0d);
    // Pre-initialize the Cast singleton with mockCastContext so RemoteCastPlayer.Builder reuses
    // it instead of attempting to load the real GMS CastContext.
    Cast unused = Cast.getSingletonInstance(mockCastContext);
    remoteCastPlayer =
        new RemoteCastPlayer.Builder(ApplicationProvider.getApplicationContext()).build();
    when(mockSessionManager.getCurrentCastSession()).thenReturn(mockCastSession);
    verify(mockSessionManager)
        .addSessionManagerListener(sessionManagerListenerCaptor.capture(), eq(CastSession.class));
    castSessionListener = sessionManagerListenerCaptor.getValue();
    // We defer the player creation to tests so we can control whether a cast session exists at the
    // time of creating the CastPlayer.
    castPlayerBuilder =
        new CastPlayer.Builder(ApplicationProvider.getApplicationContext())
            .setLocalPlayer(localPlayer)
            .setRemotePlayer(remoteCastPlayer);
  }

  @After
  public void tearDown() throws Exception {
    castPlayer.release();
    mock.close();
    Cast.reset();
  }

  @Test
  public void getDeviceInfo_whenCastSessionBecomesUnavailable_goesFromRemoteToLocal() {
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "ignored");
    castPlayer = castPlayerBuilder.build();
    castPlayer.addListener(mockListener);
    int oldPlaybackType = castPlayer.getDeviceInfo().playbackType;

    castSessionListener.onSessionEnded(mockCastSession, /* error= */ 0);

    verify(mockListener).onDeviceInfoChanged(DEVICE_INFO_LOCAL);
    assertThat(oldPlaybackType).isEqualTo(DeviceInfo.PLAYBACK_TYPE_REMOTE);
    int newPlaybackType = castPlayer.getDeviceInfo().playbackType;
    assertThat(newPlaybackType).isEqualTo(DeviceInfo.PLAYBACK_TYPE_LOCAL);
  }

  @Test
  public void getDeviceInfo_whenCastSessionBecomesAvailable_goesFromLocalToRemote() {
    // CastPlayer starts in local playback.
    castPlayer = castPlayerBuilder.build();
    castPlayer.addListener(mockListener);
    int oldPlaybackType = castPlayer.getDeviceInfo().playbackType;

    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "ignored");

    verify(mockListener).onDeviceInfoChanged(RemoteCastPlayer.DEVICE_INFO_REMOTE_EMPTY);
    assertThat(oldPlaybackType).isEqualTo(DeviceInfo.PLAYBACK_TYPE_LOCAL);
    int newPlaybackType = castPlayer.getDeviceInfo().playbackType;
    assertThat(newPlaybackType).isEqualTo(DeviceInfo.PLAYBACK_TYPE_REMOTE);
  }

  @Test
  public void defaultTransferCallback_transfersStateWhenCastSessionBecomesAvailable() {
    String sampleUrl = "http://uri";
    // CastPlayer starts in local playback.
    castPlayer = castPlayerBuilder.build();
    castPlayer.setPlayWhenReady(true);
    castPlayer.setRepeatMode(Player.REPEAT_MODE_ONE);
    castPlayer.setPlaybackParameters(new PlaybackParameters(/* speed= */ 2.0f));
    MediaItem mediaItem =
        new MediaItem.Builder().setUri(sampleUrl).setMimeType(MimeTypes.VIDEO_MP4).build();
    castPlayer.setMediaItems(
        ImmutableList.of(mediaItem), /* startIndex= */ 0, /* startPositionMs= */ 1234);
    ArgumentCaptor<MediaLoadRequestData> loadArgumentCaptor =
        ArgumentCaptor.forClass(MediaLoadRequestData.class);

    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "ignored");

    // setRepeatMode is queued behind in-flight play() and folded into load() by setMediaItems().
    verify(mockRemoteMediaClient, never()).queueSetRepeatMode(anyInt(), any());
    verify(mockRemoteMediaClient).play();
    verify(mockRemoteMediaClient).setPlaybackRate(2.0, /* customData= */ null);
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    MediaLoadRequestData mediaLoadRequestData = loadArgumentCaptor.getValue();
    MediaQueueData queueData = mediaLoadRequestData.getQueueData();
    assertThat(mediaLoadRequestData.getAutoplay()).isTrue();
    assertThat(mediaLoadRequestData.getCurrentTime()).isEqualTo(1234L);
    assertThat(mediaLoadRequestData.getPlaybackRate()).isEqualTo(2.0);
    assertThat(queueData.getStartIndex()).isEqualTo(0);
    assertThat(queueData.getStartTime()).isEqualTo(1234L);
    assertThat(queueData.getRepeatMode()).isEqualTo(MediaStatus.REPEAT_MODE_REPEAT_SINGLE);
    assertThat(castPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ONE);
    List<MediaQueueItem> mediaQueueItems = queueData.getItems();
    assertThat(mediaLoadRequestData.getMediaInfo()).isEqualTo(mediaQueueItems.get(0).getMedia());
    assertThat(mediaQueueItems.get(0).getMedia().getContentId()).isEqualTo(sampleUrl);
    assertThat(mediaQueueItems).hasSize(1);
  }

  @Test
  public void defaultTransferCallback_whenNoMediaStatus_transfersStateToLoadRequestWithoutReset() {
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(null);
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    String sampleUrl = "http://uri";
    castPlayer = castPlayerBuilder.build();
    castPlayer.setPlayWhenReady(false);
    castPlayer.setRepeatMode(Player.REPEAT_MODE_ONE);
    castPlayer.setPlaybackParameters(new PlaybackParameters(/* speed= */ 2.0f));
    MediaItem mediaItem =
        new MediaItem.Builder().setUri(sampleUrl).setMimeType(MimeTypes.VIDEO_MP4).build();
    castPlayer.setMediaItems(
        ImmutableList.of(mediaItem), /* startIndex= */ 0, /* startPositionMs= */ 1234);
    ArgumentCaptor<MediaLoadRequestData> loadArgumentCaptor =
        ArgumentCaptor.forClass(MediaLoadRequestData.class);

    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "ignored");

    verify(mockRemoteMediaClient, never()).pause();
    verify(mockRemoteMediaClient, never()).queueSetRepeatMode(anyInt(), any());
    verify(mockRemoteMediaClient, never()).setPlaybackRate(anyDouble(), any());
    verify(mockRemoteMediaClient).load(loadArgumentCaptor.capture());
    MediaLoadRequestData mediaLoadRequestData = loadArgumentCaptor.getValue();
    assertThat(mediaLoadRequestData.getAutoplay()).isFalse();
    assertThat(mediaLoadRequestData.getPlaybackRate()).isEqualTo(2.0);
    assertThat(mediaLoadRequestData.getQueueData().getRepeatMode())
        .isEqualTo(MediaStatus.REPEAT_MODE_REPEAT_SINGLE);
    assertThat(castPlayer.getPlayWhenReady()).isFalse();
    assertThat(castPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ONE);
    assertThat(castPlayer.getPlaybackParameters().speed).isEqualTo(2.0f);
  }

  @Test
  public void transferCallback_whenCastSessionBecomesAvailable_isCalledWithCorrectPlayers() {
    // CastPlayer starts in local playback.
    CastPlayer.TransferCallback mockTransferCallback = mock(CastPlayer.TransferCallback.class);
    castPlayer = castPlayerBuilder.setTransferCallback(mockTransferCallback).build();

    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "ignored");

    verify(mockTransferCallback).transferState(localPlayer, remoteCastPlayer);
  }

  @Test
  public void transferCallback_whenCastSessionBecomesUnavailable_isCalledWithCorrectPlayers() {
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "ignored");
    CastPlayer.TransferCallback mockTransferCallback = mock(CastPlayer.TransferCallback.class);
    castPlayer = castPlayerBuilder.setTransferCallback(mockTransferCallback).build();

    castSessionListener.onSessionEnded(mockCastSession, /* error= */ 0);

    verify(mockTransferCallback).transferState(remoteCastPlayer, localPlayer);
  }

  @Test
  public void setRepeatMode_dependingOnSessionAvailability_isSentToCorrectPlayer() {
    // CastPlayer starts in local playback.
    castPlayer = castPlayerBuilder.build();

    castPlayer.setRepeatMode(Player.REPEAT_MODE_ONE);
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "ignored");
    castPlayer.setRepeatMode(Player.REPEAT_MODE_ALL);

    assertThat(localPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ONE);
    assertThat(remoteCastPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ALL);
  }

  @Test
  public void release_whenCastSessionIsUnavailable_releasesBothPlayers() {
    // CastPlayer starts in local playback.
    castPlayer = castPlayerBuilder.build();

    castPlayer.release();

    assertThat(castPlayer.getDeviceInfo().playbackType).isEqualTo(DeviceInfo.PLAYBACK_TYPE_LOCAL);
    // removeSessionManagerListener indicates RemoteCastPlayer has been released.
    verify(mockSessionManager).removeSessionManagerListener(castSessionListener, CastSession.class);
    assertThat(localPlayer.released).isTrue();
  }

  @Test
  public void release_whenCastSessionIsAvailable_releasesBothPlayers() {
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "ignored");
    castPlayer = castPlayerBuilder.build();

    castPlayer.release();

    assertThat(castPlayer.getDeviceInfo().playbackType).isEqualTo(DeviceInfo.PLAYBACK_TYPE_REMOTE);
    // removeSessionManagerListener indicates RemoteCastPlayer has been released.
    verify(mockSessionManager).removeSessionManagerListener(castSessionListener, CastSession.class);
    assertThat(localPlayer.released).isTrue();
  }

  @Test
  public void playerTransfer_whenSourcePlayerIsNonIdle_callsPrepare() {
    // We need a non-empty timeline to be in a non-idle state, and check that the target player is
    // prepared as a result.
    MediaInfo mediaInfo =
        new MediaInfo.Builder("https://example.com/media.mp4")
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType("video/mp4")
            .build();
    MediaQueueItem queueItem = new MediaQueueItem.Builder(mediaInfo).setItemId(1).build();
    when(mockMediaStatus.getQueueItems()).thenReturn(ImmutableList.of(queueItem));
    when(mockMediaStatus.getCurrentItemId()).thenReturn(1);
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo);
    when(mockMediaQueue.getItemIds()).thenReturn(new int[] {1});
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "ignored");
    castPlayer = castPlayerBuilder.build();

    castSessionListener.onSessionEnded(mockCastSession, /* error= */ 0);

    assertThat(localPlayer.getPlaybackState()).isEqualTo(Player.STATE_BUFFERING);
  }

  @Test
  public void playerTransfer_whenSourcePlayerIsIdle_doesNotCallPrepare() {
    // CastPlayer starts in local playback.
    castPlayer = castPlayerBuilder.build();

    castSessionListener.onSessionEnded(mockCastSession, /* error= */ 0);

    assertThat(localPlayer.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
  }

  @Test
  public void playerTransfer_whenSessionStopped_pausesLocalPlayer() {
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "");
    castPlayer = castPlayerBuilder.build();
    castPlayer.setPlayWhenReady(true);

    castSessionListener.onSessionEnded(
        mockCastSession, RemoteCastPlayer.SESSION_END_REASON_STOPPED);

    assertThat(localPlayer.getPlayWhenReady()).isFalse();
  }

  @Test
  public void playerTransfer_whenReceiverApplicationStopped_pausesLocalPlayer() {
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "");
    castPlayer = castPlayerBuilder.build();
    castPlayer.setPlayWhenReady(true);

    castSessionListener.onSessionEnded(mockCastSession, RemoteCastPlayer.APPLICATION_STOPPED);

    assertThat(localPlayer.getPlayWhenReady()).isFalse();
  }

  @Test
  public void
      playerTransfer_whenReceiverApplicationStopsAndClearsMediaQueueBeforeSessionEnded_transfersPlaylistToLocalPlayer() {
    setUpTwoItemRemoteQueue();
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "");
    ArgumentCaptor<MediaQueue.Callback> mediaQueueCallbackCaptor =
        ArgumentCaptor.forClass(MediaQueue.Callback.class);
    verify(mockMediaQueue).registerCallback(mediaQueueCallbackCaptor.capture());
    castPlayer = castPlayerBuilder.build();

    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(null);
    when(mockMediaQueue.getItemIds()).thenReturn(new int[0]);
    mediaQueueCallbackCaptor.getValue().mediaQueueChanged();
    castSessionListener.onSessionEnded(mockCastSession, RemoteCastPlayer.APPLICATION_STOPPED);

    assertThat(localPlayer.getMediaItemCount()).isEqualTo(2);
    assertThat(castPlayer.getMediaItemCount()).isEqualTo(2);
    assertThat(localPlayer.getPlayWhenReady()).isFalse();
  }

  @Test
  public void playerTransfer_whenRouteChanged_doesNotPauseLocalPlayer() {
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "");
    castPlayer = castPlayerBuilder.build();
    castPlayer.setPlayWhenReady(true);

    castSessionListener.onSessionEnded(
        mockCastSession, RemoteCastPlayer.SESSION_END_REASON_ROUTE_CHANGE);

    assertThat(localPlayer.getPlayWhenReady()).isTrue();
  }

  @Test
  public void playerTransfer_whenSessionSuspended_pausesLocalPlayer() {
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "");
    castPlayer = castPlayerBuilder.build();
    castPlayer.setPlayWhenReady(true);

    castSessionListener.onSessionSuspended(mockCastSession, /* reason= */ 0);

    assertThat(localPlayer.getPlayWhenReady()).isFalse();
  }

  @Test
  public void
      playerTransfer_whenSessionStartFailedWithActiveSession_transfersPlaylistPausedToLocal() {
    setUpTwoItemRemoteQueue();
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "");
    ArgumentCaptor<MediaQueue.Callback> mediaQueueCallbackCaptor =
        ArgumentCaptor.forClass(MediaQueue.Callback.class);
    verify(mockMediaQueue).registerCallback(mediaQueueCallbackCaptor.capture());
    castPlayer = castPlayerBuilder.build();
    castPlayer.setPlayWhenReady(true);

    // Simulate Cast SDK clearing MediaStatus and MediaQueue before firing onSessionStartFailed.
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(null);
    when(mockMediaQueue.getItemIds()).thenReturn(new int[0]);
    mediaQueueCallbackCaptor.getValue().mediaQueueChanged();
    castSessionListener.onSessionStartFailed(mockCastSession, CastStatusCodes.NETWORK_ERROR);

    assertThat(castPlayer.getDeviceInfo().playbackType).isEqualTo(DeviceInfo.PLAYBACK_TYPE_LOCAL);
    assertThat(localPlayer.getMediaItemCount()).isEqualTo(2);
    assertThat(castPlayer.getMediaItemCount()).isEqualTo(2);
    assertThat(localPlayer.getPlayWhenReady()).isFalse();
  }

  @Test
  public void playerTransfer_whenSessionResumeFailedWithActiveSession_transfersPausedToLocal() {
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "");
    castPlayer = castPlayerBuilder.build();
    castPlayer.setPlayWhenReady(true);

    castSessionListener.onSessionResumeFailed(mockCastSession, CastStatusCodes.NETWORK_ERROR);

    assertThat(castPlayer.getDeviceInfo().playbackType).isEqualTo(DeviceInfo.PLAYBACK_TYPE_LOCAL);
    assertThat(localPlayer.getPlayWhenReady()).isFalse();
  }

  @Test
  public void playerTransfer_whenSessionStartFailedDuringLocalPlayback_keepsLocalPlaybackRunning() {
    castPlayer = castPlayerBuilder.build();
    castPlayer.setMediaItem(MediaItem.fromUri("https://example.com/media.mp4"));
    castPlayer.setPlayWhenReady(true);

    castSessionListener.onSessionStartFailed(mockCastSession, CastStatusCodes.NETWORK_ERROR);

    assertThat(castPlayer.getDeviceInfo().playbackType).isEqualTo(DeviceInfo.PLAYBACK_TYPE_LOCAL);
    assertThat(localPlayer.getMediaItemCount()).isEqualTo(1);
    assertThat(localPlayer.getPlayWhenReady()).isTrue();
  }

  @Test
  public void playerTransfer_whenSessionStarted_doesNotPauseRemotePlayer() {
    castPlayer = castPlayerBuilder.build();
    castPlayer.setMediaItem(MediaItem.fromUri("http://uri"));
    castPlayer.setPlayWhenReady(true);

    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "");

    // Verify the remote player inherited the playing state and was NOT explicitly paused
    assertThat(castPlayer.getPlayWhenReady()).isTrue();
    // Verify that the command was actually forwarded to the Cast SDK
    verify(mockRemoteMediaClient).play();
  }

  @Test
  public void
      playerTransfer_whenSessionStartedWithEmptyLocalPlayer_doesNotPausePlayingRemotePlayer() {
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    castPlayer = castPlayerBuilder.build();
    castPlayer.clearMediaItems();
    castPlayer.setPlayWhenReady(false);

    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "");
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(castPlayer.getPlayWhenReady()).isTrue();
    verify(mockRemoteMediaClient, never()).pause();
  }

  @Test
  public void
      playerTransfer_whenSessionStartedWithEmptyLocalPlayer_doesNotPlayPausedRemotePlayer() {
    when(mockRemoteMediaClient.isPaused()).thenReturn(true);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PAUSED);
    castPlayer = castPlayerBuilder.build();
    castPlayer.clearMediaItems();
    castPlayer.setPlayWhenReady(true);

    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "");
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(castPlayer.getPlayWhenReady()).isFalse();
    verify(mockRemoteMediaClient, never()).play();
  }

  @Test
  public void
      playerTransfer_whenSessionEndsWithUnconfirmedAddedItems_transfersAddedItemsToLocalPlayer() {
    when(mockRemoteMediaClient.queueInsertItems(any(), anyInt(), any()))
        .thenReturn(mockPendingResult);
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "session_1");
    castPlayer = castPlayerBuilder.build();
    MediaItem item1 =
        new MediaItem.Builder()
            .setMediaId("item_1")
            .setUri("https://example.com/media1.mp4")
            .setMimeType(MimeTypes.VIDEO_MP4)
            .build();
    MediaItem item2 =
        new MediaItem.Builder()
            .setMediaId("item_2")
            .setUri("https://example.com/media2.mp4")
            .setMimeType(MimeTypes.VIDEO_MP4)
            .build();
    castPlayer.setMediaItems(ImmutableList.of(item1));
    castPlayer.addMediaItems(ImmutableList.of(item2));

    castSessionListener.onSessionEnded(
        mockCastSession, RemoteCastPlayer.SESSION_END_REASON_STOPPED);

    assertThat(localPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
    assertThat(castPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(2);
  }

  @Test
  public void playerTransfer_castToLocalClearPlaylistAndBackToCast_clearsRemotePlayerSnapshots() {
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "session_1");
    castPlayer = castPlayerBuilder.build();
    MediaItem item1 =
        new MediaItem.Builder()
            .setMediaId("item_1")
            .setUri("https://example.com/media1.mp4")
            .setMimeType(MimeTypes.VIDEO_MP4)
            .build();
    castPlayer.setMediaItems(ImmutableList.of(item1));

    // Cast -> Local
    castSessionListener.onSessionEnded(
        mockCastSession, RemoteCastPlayer.SESSION_END_REASON_STOPPED);
    assertThat(castPlayer.getCurrentTimeline().getWindowCount()).isEqualTo(1);

    // Clear items while on Local
    castPlayer.setMediaItems(ImmutableList.of());
    assertThat(castPlayer.getCurrentTimeline().isEmpty()).isTrue();

    // Local -> Cast (new session with no media loaded on receiver)
    when(mockRemoteMediaClient.getMediaStatus()).thenReturn(null);
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "session_2");

    assertThat(castPlayer.getCurrentTimeline().isEmpty()).isTrue();
    assertThat(remoteCastPlayer.getCurrentTimeline().isEmpty()).isTrue();
  }

  @Test
  public void
      onCastSessionAvailable_whenSessionStartedByIntentToJoin_doesNotCallTransferCallback() {
    when(mockCastSession.startedByIntentToJoin()).thenReturn(true);
    CastPlayer.TransferCallback mockTransferCallback = mock(CastPlayer.TransferCallback.class);
    castPlayer = castPlayerBuilder.setTransferCallback(mockTransferCallback).build();

    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "ignored");

    verify(mockTransferCallback, never()).transferState(any(), any());
  }

  @Test
  public void
      onCastSessionAvailable_whenSessionStartedByIntentToJoin_preservesPlayingRemoteState() {
    String remoteUrl = "https://example.com/remote.mp4";
    MediaInfo remoteMediaInfo =
        new MediaInfo.Builder(remoteUrl)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(MimeTypes.VIDEO_MP4)
            .build();
    MediaQueueItem remoteQueueItem =
        new MediaQueueItem.Builder(remoteMediaInfo).setItemId(1).build();
    when(mockMediaStatus.getQueueItems()).thenReturn(ImmutableList.of(remoteQueueItem));
    when(mockMediaStatus.getCurrentItemId()).thenReturn(1);
    when(mockMediaStatus.getMediaInfo()).thenReturn(remoteMediaInfo);
    when(mockMediaStatus.getQueueRepeatMode()).thenReturn(MediaStatus.REPEAT_MODE_REPEAT_ALL);
    when(mockMediaStatus.getPlaybackRate()).thenReturn(1.5d);
    when(mockMediaQueue.getItemIds()).thenReturn(new int[] {1});
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockCastSession.startedByIntentToJoin()).thenReturn(true);
    castPlayer = castPlayerBuilder.build();
    MediaItem localItem =
        new MediaItem.Builder()
            .setUri("https://example.com/local.mp4")
            .setMimeType(MimeTypes.VIDEO_MP4)
            .build();
    castPlayer.setMediaItems(
        ImmutableList.of(localItem), /* startIndex= */ 0, /* startPositionMs= */ 1234);
    castPlayer.setPlayWhenReady(false);
    castPlayer.setRepeatMode(Player.REPEAT_MODE_ONE);
    castPlayer.setPlaybackParameters(new PlaybackParameters(/* speed= */ 2.0f));
    castPlayer.prepare();

    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "ignored");
    shadowOf(Looper.getMainLooper()).idle();

    verify(mockRemoteMediaClient, never()).load(any(MediaLoadRequestData.class));
    verify(mockRemoteMediaClient, never()).pause();
    verify(mockRemoteMediaClient, never()).play();
    verify(mockRemoteMediaClient, never()).queueSetRepeatMode(anyInt(), any());
    verify(mockRemoteMediaClient, never()).setPlaybackRate(anyDouble(), any());
    assertThat(castPlayer.getDeviceInfo().playbackType).isEqualTo(DeviceInfo.PLAYBACK_TYPE_REMOTE);
    assertThat(castPlayer.getPlayWhenReady()).isTrue();
    assertThat(castPlayer.getRepeatMode()).isEqualTo(Player.REPEAT_MODE_ALL);
    assertThat(castPlayer.getPlaybackParameters().speed).isEqualTo(1.5f);
    assertThat(castPlayer.getMediaItemCount()).isEqualTo(1);
    assertThat(castPlayer.getCurrentMediaItem().mediaId).isEqualTo(remoteUrl);
    assertThat(localPlayer.getPlaybackState()).isEqualTo(Player.STATE_IDLE);
  }

  @Test
  public void onCastSessionAvailable_whenSessionStartedByIntentToJoin_preservesPausedRemoteState() {
    String remoteUrl = "https://example.com/remote.mp4";
    MediaInfo remoteMediaInfo =
        new MediaInfo.Builder(remoteUrl)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(MimeTypes.VIDEO_MP4)
            .build();
    MediaQueueItem remoteQueueItem =
        new MediaQueueItem.Builder(remoteMediaInfo).setItemId(1).build();
    when(mockMediaStatus.getQueueItems()).thenReturn(ImmutableList.of(remoteQueueItem));
    when(mockMediaStatus.getCurrentItemId()).thenReturn(1);
    when(mockMediaStatus.getMediaInfo()).thenReturn(remoteMediaInfo);
    when(mockMediaQueue.getItemIds()).thenReturn(new int[] {1});
    when(mockRemoteMediaClient.isPaused()).thenReturn(true);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PAUSED);
    when(mockCastSession.startedByIntentToJoin()).thenReturn(true);
    castPlayer = castPlayerBuilder.build();
    MediaItem localItem =
        new MediaItem.Builder()
            .setUri("https://example.com/local.mp4")
            .setMimeType(MimeTypes.VIDEO_MP4)
            .build();
    castPlayer.setMediaItems(
        ImmutableList.of(localItem), /* startIndex= */ 0, /* startPositionMs= */ 1234);
    castPlayer.setPlayWhenReady(true);
    castPlayer.prepare();

    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "ignored");
    shadowOf(Looper.getMainLooper()).idle();

    verify(mockRemoteMediaClient, never()).load(any(MediaLoadRequestData.class));
    verify(mockRemoteMediaClient, never()).play();
    assertThat(castPlayer.getPlayWhenReady()).isFalse();
    assertThat(castPlayer.getMediaItemCount()).isEqualTo(1);
    assertThat(castPlayer.getCurrentMediaItem().mediaId).isEqualTo(remoteUrl);
  }

  @Test
  public void
      onCastSessionUnavailable_whenSessionStartedByIntentToJoin_transfersRemoteStateToLocal() {
    String remoteUrl = "https://example.com/remote.mp4";
    MediaInfo remoteMediaInfo =
        new MediaInfo.Builder(remoteUrl)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(MimeTypes.VIDEO_MP4)
            .build();
    MediaQueueItem remoteQueueItem =
        new MediaQueueItem.Builder(remoteMediaInfo).setItemId(1).build();
    when(mockMediaStatus.getQueueItems()).thenReturn(ImmutableList.of(remoteQueueItem));
    when(mockMediaStatus.getCurrentItemId()).thenReturn(1);
    when(mockMediaStatus.getMediaInfo()).thenReturn(remoteMediaInfo);
    when(mockMediaQueue.getItemIds()).thenReturn(new int[] {1});
    when(mockRemoteMediaClient.isPaused()).thenReturn(false);
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
    when(mockCastSession.startedByIntentToJoin()).thenReturn(true);
    castPlayer = castPlayerBuilder.build();
    castPlayer.setMediaItem(MediaItem.fromUri("https://example.com/local.mp4"));
    castSessionListener.onSessionStarted(mockCastSession, /* sessionId= */ "ignored");
    shadowOf(Looper.getMainLooper()).idle();

    castSessionListener.onSessionEnded(
        mockCastSession, RemoteCastPlayer.SESSION_END_REASON_ROUTE_CHANGE);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(castPlayer.getDeviceInfo().playbackType).isEqualTo(DeviceInfo.PLAYBACK_TYPE_LOCAL);
    assertThat(localPlayer.getMediaItemCount()).isEqualTo(1);
    assertThat(localPlayer.getCurrentMediaItem().mediaId).isEqualTo(remoteUrl);
    assertThat(localPlayer.getPlayWhenReady()).isTrue();
  }

  private void setUpTwoItemRemoteQueue() {
    MediaInfo mediaInfo1 =
        new MediaInfo.Builder("https://example.com/media1.mp4")
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(MimeTypes.VIDEO_MP4)
            .build();
    MediaInfo mediaInfo2 =
        new MediaInfo.Builder("https://example.com/media2.mp4")
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(MimeTypes.VIDEO_MP4)
            .build();
    MediaQueueItem queueItem1 = new MediaQueueItem.Builder(mediaInfo1).setItemId(1).build();
    MediaQueueItem queueItem2 = new MediaQueueItem.Builder(mediaInfo2).setItemId(2).build();
    when(mockMediaStatus.getQueueItems()).thenReturn(ImmutableList.of(queueItem1, queueItem2));
    when(mockMediaStatus.getCurrentItemId()).thenReturn(1);
    when(mockMediaStatus.getMediaInfo()).thenReturn(mediaInfo1);
    when(mockMediaQueue.getItemIds()).thenReturn(new int[] {1, 2});
    when(mockRemoteMediaClient.getPlayerState()).thenReturn(MediaStatus.PLAYER_STATE_PLAYING);
  }
}
